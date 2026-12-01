package hr.algebra.sitelog.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * Settings of the AI incident draft feature ({@code sitelog.ai.*}, see application.yml and
 * application-ai.yml). The connection to the provider (API key, model, max tokens, timeout,
 * retries) is configured by Spring AI under {@code spring.ai.anthropic.*}.
 *
 * @param dailyRequestLimit calls to the extractor allowed per user per day (request cap);
 * {@code 0} switches the feature off for everyone
 * @param maxShiftNoteLength longest shift note sent to the model, in characters (a longer one
 * is refused before any call, which also bounds the input tokens of one request)
 * @param nativeStructuredOutput {@code true}: the JSON schema of the answer is sent to the API
 * ({@code output_config.format}) and enforced by the provider; {@code false}: Spring AI appends
 * the schema to the prompt as text instead
 * @param effort Anthropic effort level ({@code low}, {@code medium}, {@code high}...); a
 * classification task does not need more than {@code low}
 */
@ConfigurationProperties("sitelog.ai")
@Validated
public record AiProperties(@DefaultValue("20") @PositiveOrZero int dailyRequestLimit,
		@DefaultValue("4000") @Positive int maxShiftNoteLength, @DefaultValue("true") boolean nativeStructuredOutput,
		@DefaultValue("low") @NotBlank String effort) {

}
