package hr.algebra.sitelog.ai.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Registers {@link AiProperties}. Which {@code IncidentDraftExtractor} runs is decided by the
 * Spring profile: {@code ai} selects the Anthropic adapter, every other profile (dev, test,
 * stub, prod without a key) the deterministic stub.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

}
