package hr.algebra.sitelog.ai.adapter;

import java.io.InterruptedIOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.messages.OutputConfig;

import hr.algebra.sitelog.ai.config.AiProperties;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.CrewSummary;
import hr.algebra.sitelog.ai.service.IncidentDraftExtractionException;
import hr.algebra.sitelog.ai.service.IncidentDraftExtractor;
import hr.algebra.sitelog.ai.service.IncidentDraftProposal;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real adapter: Anthropic Claude through Spring AI 2.x ({@code spring-ai-starter-model-anthropic}),
 * active only with the {@code ai} profile.
 *
 * <p>One call per shift note:
 * <ul>
 * <li><b>system prompt</b> - {@code prompts/incident-draft.st} (StringTemplate) with the active
 * crews and the answer language as parameters;</li>
 * <li><b>user message</b> - the shift note, wrapped in {@code <shift_note>} tags and never
 * rendered as a template, so nothing typed in a note can change the instructions;</li>
 * <li><b>structured output</b> - {@code .entity(...)} with a {@link BeanOutputConverter} of
 * {@link IncidentDraftProposal}; with native structured output on, the JSON schema goes to the
 * API ({@code output_config.format}) and the provider enforces it;</li>
 * <li><b>cost</b> - model, {@code max-tokens}, timeout and retries come from
 * {@code spring.ai.anthropic.*} (application-ai.yml); here thinking is switched off and the
 * effort set low, a classification does not need either.</li>
 * </ul>
 * The answer is mapped leniently (unknown properties ignored, enums case-insensitive, an
 * unknown enum value becomes null) so the validator can still keep the valid fields.
 *
 * <p>Failures are translated into {@link IncidentDraftExtractionException} with a
 * {@link ManualInputReason} (see {@link #classify}); the service turns them into a
 * NEEDS_MANUAL_INPUT draft. Timeout and the single retry are done by the Anthropic SDK client
 * ({@code spring.ai.anthropic.timeout}, {@code spring.ai.anthropic.max-retries}).
 */
// Real adapter (profile 'ai'): Claude through Spring AI with a system prompt and structured output.
@Component
@Profile("ai")
public class AnthropicIncidentDraftExtractor implements IncidentDraftExtractor {

	static final String NOTE_START = "<shift_note>";

	static final String NOTE_END = "</shift_note>";

	static final String NO_CREWS = "(no active crews are registered)";

	private static final Logger LOG = LoggerFactory.getLogger(AnthropicIncidentDraftExtractor.class);

	private final ChatClient chatClient;

	private final Resource systemPrompt;

	private final AiProperties properties;

	private final BeanOutputConverter<IncidentDraftProposal> outputConverter;

	public AnthropicIncidentDraftExtractor(ChatClient.Builder chatClientBuilder,
			@Value("classpath:prompts/incident-draft.st") Resource systemPrompt, AiProperties properties) {
		this.chatClient = chatClientBuilder.build();
		this.systemPrompt = systemPrompt;
		this.properties = properties;
		this.outputConverter = new BeanOutputConverter<>(IncidentDraftProposal.class, lenientMapper());
	}

	@Override
	public IncidentDraftProposal extract(String shiftNote, List<CrewSummary> crewsOnSite, Locale locale) {
		IncidentDraftProposal proposal;
		try {
			ChatClient.ChatClientRequestSpec request = chatClient.prompt()
				.system(system -> system.text(systemPrompt)
					.param("crews", crewLines(crewsOnSite))
					.param("language", languageName(locale)))
				.user(wrapNote(shiftNote))
				.options(AnthropicChatOptions.builder()
					.thinkingDisabled()
					.effort(OutputConfig.Effort.of(properties.effort().toLowerCase(Locale.ROOT))));
			if (properties.nativeStructuredOutput()) {
				request = request.advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT);
			}
			// The model's JSON is mapped onto IncidentDraftProposal; a failure is classified (timeout, 429, invalid output) and the draft asks for manual input.
			proposal = request.call().entity(outputConverter);
		}
		catch (RuntimeException ex) {
			ManualInputReason reason = classify(ex);
			if (reason == ManualInputReason.PROVIDER_UNAVAILABLE) {
				LOG.error("Anthropic call failed", ex);
			}
			throw new IncidentDraftExtractionException(reason, "Anthropic call failed: " + ex.getMessage(), ex);
		}
		if (proposal == null) {
			throw new IncidentDraftExtractionException(ManualInputReason.INVALID_OUTPUT, "empty answer from the model");
		}
		return proposal;
	}

	/**
	 * Which failure it was, from the exception and its causes: the provider's 429, a timeout
	 * (socket or request timeout, after the SDK's retry), an answer that is not the expected
	 * JSON, or anything else (network error, 5xx, overloaded, wrong API key) as "provider
	 * unavailable". The whole cause chain is searched because Spring AI and the SDK wrap the
	 * original exception (an IO exception around a socket timeout, for example).
	 */
	static ManualInputReason classify(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
			if (cause instanceof RateLimitException) {
				return ManualInputReason.RATE_LIMITED;
			}
			if (cause instanceof InterruptedIOException || cause instanceof TimeoutException) {
				return ManualInputReason.TIMEOUT;
			}
			if (cause instanceof JacksonException) {
				return ManualInputReason.INVALID_OUTPUT;
			}
			if (cause instanceof UnauthorizedException) {
				LOG.error("Anthropic rejected the API key (check ANTHROPIC_API_KEY)");
				return ManualInputReason.PROVIDER_UNAVAILABLE;
			}
		}
		return ManualInputReason.PROVIDER_UNAVAILABLE;
	}

	/** One line per crew: {@code - id 3: Elektro Novak (electrical)}. */
	static String crewLines(List<CrewSummary> crews) {
		if (crews.isEmpty()) {
			return NO_CREWS;
		}
		return crews.stream()
			.map(crew -> "- id " + crew.id() + ": " + oneLine(crew.name()) + " (" + oneLine(crew.trade()) + ")")
			.collect(Collectors.joining("\n"));
	}

	/** English name of the language the free-text fields must be written in. */
	static String languageName(Locale locale) {
		String name = locale == null ? "" : locale.getDisplayLanguage(Locale.ENGLISH);
		return name.isEmpty() ? "English" : name;
	}

	/** The note between tags; a closing tag typed inside the note is removed so it cannot end the block early. */
	static String wrapNote(String shiftNote) {
		return NOTE_START + "\n" + shiftNote.replace(NOTE_END, "").replace(NOTE_START, "") + "\n" + NOTE_END;
	}

	private static String oneLine(String text) {
		return text == null ? "" : text.replaceAll("\\s+", " ").strip();
	}

	/**
	 * Mapper for the answer: tolerant, so one bad field does not lose the whole proposal. The
	 * validator then rejects what is missing.
	 */
	static JsonMapper lenientMapper() {
		return JsonMapper.builder()
			.addModules(JacksonUtils.instantiateAvailableModules())
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
			.enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
			.enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
			.build();
	}

}
