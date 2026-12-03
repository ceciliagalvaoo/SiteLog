package hr.algebra.sitelog.report.repository;

import java.time.Instant;
import java.time.LocalDate;

import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;

/**
 * One row of the report's corrective action table: the action with its incident, site and
 * optional assignee, read in one statement (constructor expression, no entities).
 *
 * @param assigneeName {@code null} when nobody is assigned (optional relation)
 * @param status       the stored status; the service derives the status shown as of today
 */
public record ComplianceActionRow(Long id, String description, Long incidentId, String incidentTitle, Long siteId,
		String siteCode, String assigneeName, LocalDate dueDate, CorrectiveActionStatus status, Instant completedAt) {
}
