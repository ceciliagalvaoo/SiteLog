package hr.algebra.sitelog.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.attoparser.config.ParseConfiguration;
import org.attoparser.dom.DOMMarkupParser;
import org.attoparser.dom.Document;
import org.attoparser.dom.Element;
import org.attoparser.dom.INestableNode;
import org.attoparser.dom.INode;
import org.attoparser.dom.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.domain.ReopenStatus;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.site.service.SiteStatusFilter;
import hr.algebra.sitelog.user.domain.RoleName;

/**
 * Static i18n audit (LO7), no Spring context: the two bundles have exactly the same keys, no empty
 * value, no duplicate key, the same arguments in both languages and valid MessageFormat patterns;
 * every key is referenced from the code or the templates (keys built at run time as
 * {@code prefix + enum} count through their prefix, and every enum constant behind such a prefix
 * has its key); and no template contains visible text that does not come from a message key.
 *
 * <p>Paths are relative to the Maven base directory, where Surefire runs the tests.
 */
public class MessageBundleAuditTests {

	public static final Path RESOURCES = Path.of("src/main/resources");

	static final Path TEMPLATES = RESOURCES.resolve("templates");

	static final Path MAIN = Path.of("src/main");

	static Map<String, String> en;

	static Map<String, String> hr;

	@BeforeAll
	static void loadBundles() throws IOException {
		en = load(RESOURCES.resolve("messages.properties"));
		hr = load(RESOURCES.resolve("messages_hr.properties"));
	}

	/**
	 * Reads a bundle line by line (UTF-8, as {@code spring.messages} reads it), keeping the order
	 * and failing on a duplicate key, which {@link java.util.Properties} would silently overwrite.
	 */
	public static Map<String, String> load(Path file) throws IOException {
		Map<String, String> entries = new LinkedHashMap<>();
		List<String> duplicates = new ArrayList<>();
		for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			String trimmed = line.strip();
			if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
				continue;
			}
			assertThat(trimmed).as("line continuation is not used in %s", file).doesNotEndWith("\\");
			int separator = trimmed.indexOf('=');
			assertThat(separator).as("key=value line in %s: %s", file, trimmed).isPositive();
			String key = trimmed.substring(0, separator).strip();
			if (entries.put(key, trimmed.substring(separator + 1).strip()) != null) {
				duplicates.add(key);
			}
		}
		assertThat(duplicates).as("duplicate keys in %s", file).isEmpty();
		return entries;
	}

	// ---------------------------------------------------------------- bundles

	@Test
	void bothLanguagesHaveExactlyTheSameKeys() {
		assertThat(new TreeSet<>(hr.keySet())).as("keys only in messages.properties are missing in Croatian")
			.containsAll(en.keySet());
		assertThat(new TreeSet<>(en.keySet())).as("keys only in messages_hr.properties are missing in English")
			.containsAll(hr.keySet());
	}

	@Test
	void noValueIsEmpty() {
		assertThat(en.entrySet().stream().filter(e -> e.getValue().isBlank()).map(Map.Entry::getKey))
			.as("empty English values").isEmpty();
		assertThat(hr.entrySet().stream().filter(e -> e.getValue().isBlank()).map(Map.Entry::getKey))
			.as("empty Croatian values").isEmpty();
	}

	private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d+|[a-z]+)[,}]");

	private static Set<String> arguments(String value) {
		Set<String> found = new TreeSet<>();
		Matcher matcher = ARGUMENT.matcher(value);
		while (matcher.find()) {
			found.add(matcher.group(1));
		}
		return found;
	}

	/** {0}, {1}... (MessageFormat) and {min}, {max} (Bean Validation) must exist in both languages. */
	@Test
	void bothLanguagesUseTheSameArguments() {
		List<String> mismatches = en.keySet().stream()
			.filter(hr::containsKey)
			.filter(key -> !arguments(en.get(key)).equals(arguments(hr.get(key))))
			.map(key -> key + " en" + arguments(en.get(key)) + " hr" + arguments(hr.get(key)))
			.toList();
		assertThat(mismatches).isEmpty();
	}

	/**
	 * A value with {0} is a MessageFormat pattern: it must parse, and a lone apostrophe would be
	 * eaten (it starts a quoted section), so it has to be written twice.
	 */
	@Test
	void messagesWithArgumentsAreValidMessageFormatPatterns() {
		List<String> problems = new ArrayList<>();
		for (Map.Entry<String, Map<String, String>> bundle : Map.of("en", en, "hr", hr).entrySet()) {
			Locale locale = Locale.forLanguageTag(bundle.getKey());
			bundle.getValue().forEach((key, value) -> {
				if (!value.matches("(?s).*\\{\\d.*")) {
					return;
				}
				try {
					new MessageFormat(value, locale);
				}
				catch (IllegalArgumentException ex) {
					problems.add(bundle.getKey() + " " + key + ": " + ex.getMessage());
				}
				if (value.replace("''", "").contains("'")) {
					problems.add(bundle.getKey() + " " + key + ": single apostrophe in a pattern with arguments");
				}
			});
		}
		assertThat(problems).isEmpty();
	}

	// ---------------------------------------------------------------- keys are used

	/** A key in quotes, after #{ or before ( : 'format.date', "audit.action.", #{site.list.title(... */
	private static final Pattern KEY_LITERAL = Pattern.compile("[\"'|{]([a-zA-Z][\\w-]*(?:\\.[\\w-]+)+)");

	/** The start of a key completed at run time: 'status.' + family, "audit.action." + name(). */
	private static final Pattern KEY_PREFIX = Pattern.compile("[\"'|{]([a-zA-Z][\\w-]*(?:\\.[\\w-]+)*\\.)(?:[\"'|]|\\$\\{)");

	static String allSources() throws IOException {
		StringBuilder sources = new StringBuilder();
		try (Stream<Path> files = Files.walk(MAIN)) {
			for (Path file : files.filter(Files::isRegularFile)
				.filter(f -> f.toString().matches(".*\\.(java|html|js)$"))
				.toList()) {
				sources.append(Files.readString(file, StandardCharsets.UTF_8)).append('\n');
			}
		}
		return sources.toString();
	}

	/**
	 * Every key is referenced somewhere in src/main. Keys Spring resolves by convention are not
	 * referenced by name: {@code typeMismatch.*} (DataBinder conversion errors) and
	 * {@code NotNull.form.field} style codes (Bean Validation error codes).
	 */
	@Test
	void everyKeyIsReferencedFromTheCodeOrTheTemplates() throws IOException {
		String sources = allSources();
		Set<String> literals = new TreeSet<>();
		Matcher literal = KEY_LITERAL.matcher(sources);
		while (literal.find()) {
			literals.add(literal.group(1));
		}
		Set<String> prefixes = new TreeSet<>();
		Matcher prefix = KEY_PREFIX.matcher(sources);
		while (prefix.find()) {
			prefixes.add(prefix.group(1));
		}
		List<String> unused = en.keySet().stream()
			.filter(key -> !key.startsWith("typeMismatch") && !key.matches("[A-Z]\\w*\\..*"))
			.filter(key -> !literals.contains(key))
			.filter(key -> prefixes.stream().noneMatch(key::startsWith))
			.toList();
		assertThat(unused).as("keys no template or class refers to").isEmpty();
	}

	/** Keys built as prefix + enum constant: every constant needs its text in both languages. */
	@Test
	void everyEnumShownInTheUiHasATextInBothLanguages() {
		Map<String, Class<? extends Enum<?>>> labelled = new LinkedHashMap<>();
		labelled.put("status.log.", LogStatus.class);
		labelled.put("status.incident.", IncidentStatus.class);
		labelled.put("status.severity.", Severity.class);
		labelled.put("incident.severityGuide.", Severity.class);
		labelled.put("status.action.", CorrectiveActionStatus.class);
		labelled.put("status.draft.", IncidentDraftStatus.class);
		labelled.put("status.reopen.", ReopenStatus.class);
		labelled.put("status.role.", RoleName.class);
		labelled.put("role.", RoleName.class);
		labelled.put("weather.", Weather.class);
		labelled.put("incident.category.", IncidentCategory.class);
		labelled.put("audit.action.", DomainActionType.class);
		labelled.put("notification.type.", NotificationType.class);
		labelled.put("notification.body.", NotificationType.class);
		labelled.put("aiDraft.manualReason.", ManualInputReason.class);
		labelled.put("site.status.filter.", SiteStatusFilter.class);
		labelled.put("report.compliance.actionFilter.", ActionFilter.class);
		List<String> missing = new ArrayList<>();
		labelled.forEach((prefix, type) -> {
			for (Enum<?> constant : type.getEnumConstants()) {
				String key = prefix + constant.name();
				if (!en.containsKey(key) || !hr.containsKey(key)) {
					missing.add(key);
				}
			}
		});
		assertThat(missing).isEmpty();
	}

	// ---------------------------------------------------------------- templates

	/** Thymeleaf attributes whose element body is replaced at render time. */
	private static final Set<String> REPLACING = Set.of("th:text", "th:utext", "th:replace", "th:insert", "th:errors");

	/** Visible or announced attributes that need a th: version when they carry words. */
	private static final List<String> TEXT_ATTRIBUTES = List.of("placeholder", "title", "aria-label", "alt", "label");

	private static final Pattern WORD = Pattern.compile("\\p{L}{2,}");

	record Literal(Path file, Integer line, String where, String text) {

		@Override
		public String toString() {
			return TEMPLATES.relativize(file) + ":" + line + " " + where + " \"" + text + "\"";
		}

	}

	/**
	 * No template shows text of its own: every word on a screen comes from #{...}, th:text or
	 * th:errors. The prototype text inside a th:text element (natural templating) is fine, it is
	 * replaced. Text inside an element with a {@code lang} attribute is a language's own name
	 * (EN / HR in the switcher) and stays as it is on purpose.
	 */
	@Test
	void templatesHaveNoHardCodedText() throws Exception {
		DOMMarkupParser parser = new DOMMarkupParser(ParseConfiguration.htmlConfiguration());
		List<Literal> literals = new ArrayList<>();
		try (Stream<Path> files = Files.walk(TEMPLATES)) {
			for (Path file : files.filter(f -> f.toString().endsWith(".html")).toList()) {
				Document document = parser.parse(Files.readString(file, StandardCharsets.UTF_8));
				collectLiterals(file, document, false, literals);
			}
		}
		assertThat(literals).as("visible text that does not come from a message key").isEmpty();
	}

	private static void collectLiterals(Path file, INestableNode parent, boolean replaced, List<Literal> out) {
		for (INode node : parent.getChildren()) {
			if (node instanceof Text text && !replaced) {
				String content = text.getContent().strip();
				if (WORD.matcher(content).find() && !content.startsWith("[[") && !content.startsWith("[(")) {
					out.add(new Literal(file, text.getLine(), "text", content));
				}
			}
			else if (node instanceof Element element) {
				Map<String, String> attributes = element.getAttributeMap();
				String name = element.getElementName().toLowerCase(Locale.ROOT);
				if (!replaced) {
					for (String attribute : TEXT_ATTRIBUTES) {
						String value = attributes.get(attribute);
						if (value != null && WORD.matcher(value).find() && !attributes.containsKey("th:" + attribute)
								&& !attributes.containsKey("th:attr")) {
							out.add(new Literal(file, element.getLine(), "@" + attribute, value));
						}
					}
				}
				boolean bodyReplaced = replaced || name.equals("script") || name.equals("style")
						|| (!name.equals("html") && attributes.containsKey("lang"))
						|| (!name.equals("html") && REPLACING.stream().anyMatch(attributes::containsKey))
						|| "all".equals(attributes.get("th:remove")) || "body".equals(attributes.get("th:remove"));
				collectLiterals(file, element, bodyReplaced, out);
			}
		}
	}

}
