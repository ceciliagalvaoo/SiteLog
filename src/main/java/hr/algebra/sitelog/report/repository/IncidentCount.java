package hr.algebra.sitelog.report.repository;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * Number of incidents of the period with one combination of severity, category and status
 * ({@code GROUP BY i.severity, i.category, i.status}). The service adds the rows up per
 * dimension, so one statement answers "by severity", "by category" and "by status".
 */
public record IncidentCount(Severity severity, IncidentCategory category, IncidentStatus status, long count) {
}
