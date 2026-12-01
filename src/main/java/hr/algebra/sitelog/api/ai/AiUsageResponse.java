package hr.algebra.sitelog.api.ai;

import hr.algebra.sitelog.ai.service.AiUsageToday;
import io.swagger.v3.oas.annotations.media.Schema;

/** The caller's AI requests today against the daily cap. */
@Schema(description = "AI request cap of the signed-in user for today")
public record AiUsageResponse(@Schema(example = "3") int used, @Schema(example = "20") int limit,
		@Schema(example = "17") int remaining) {

	static AiUsageResponse of(AiUsageToday usage) {
		return new AiUsageResponse(usage.used(), usage.limit(), usage.remaining());
	}

}
