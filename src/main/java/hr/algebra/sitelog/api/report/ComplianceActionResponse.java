package hr.algebra.sitelog.api.report;

import java.time.LocalDate;
import java.time.OffsetDateTime;

import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.report.service.ComplianceActionItem;
import io.swagger.v3.oas.annotations.media.Schema;

/** One row of the report's corrective action table. */
@Schema(description = "Corrective action of an incident of the report period")
public record ComplianceActionResponse(
		Long id,
		String description,
		Long incidentId,
		String incidentTitle,
		Long siteId,
		String siteCode,
		@Schema(nullable = true) String assigneeName,
		LocalDate dueDate,
		@Schema(description = "As of today: OPEN, DONE, or OVERDUE (also an OPEN action past its due date)")
		CorrectiveActionStatus status,
		@Schema(nullable = true) OffsetDateTime completedAt,
		@Schema(nullable = true, description = "Done on or before the due date; null unless DONE") Boolean onTime) {

	static ComplianceActionResponse of(ComplianceActionItem item) {
		return new ComplianceActionResponse(item.id(), item.description(), item.incidentId(), item.incidentTitle(),
				item.siteId(), item.siteCode(), item.assigneeName(), item.dueDate(), item.status(),
				item.completedAt() == null ? null : item.completedAt().toOffsetDateTime(), item.onTime());
	}

}
