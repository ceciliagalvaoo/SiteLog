package hr.algebra.sitelog.report.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.report.repository.ComplianceActionRow;

/**
 * One row of the report's corrective action table (Action, Incident, Assignee, Due date, Status).
 *
 * @param status       as of today: an OPEN action past its due date shows as OVERDUE even before
 *                     the nightly job has marked it
 * @param assigneeName {@code null} when nobody is assigned
 * @param completedAt  in the sites' time zone, {@code null} unless DONE
 * @param onTime       DONE on or before the due date; {@code null} unless DONE
 * @param completionNote  what was done; {@code null} unless DONE
 * @param completedByName who marked it as done; {@code null} unless DONE (and before V15)
 */
public record ComplianceActionItem(Long id, String description, Long incidentId, String incidentTitle, Long siteId,
		String siteCode, String assigneeName, LocalDate dueDate, CorrectiveActionStatus status,
		ZonedDateTime completedAt, Boolean onTime, String completionNote, String completedByName) {

	static ComplianceActionItem of(ComplianceActionRow row, LocalDate today, ZoneId zone) {
		CorrectiveActionStatus status = row.status() == CorrectiveActionStatus.OPEN && row.dueDate().isBefore(today)
				? CorrectiveActionStatus.OVERDUE : row.status();
		ZonedDateTime completedAt = row.completedAt() == null ? null : row.completedAt().atZone(zone);
		Boolean onTime = completedAt == null ? null : !completedAt.toLocalDate().isAfter(row.dueDate());
		return new ComplianceActionItem(row.id(), row.description(), row.incidentId(), row.incidentTitle(),
				row.siteId(), row.siteCode(), row.assigneeName(), row.dueDate(), status, completedAt, onTime,
				row.completionNote(), row.completedByName());
	}

}
