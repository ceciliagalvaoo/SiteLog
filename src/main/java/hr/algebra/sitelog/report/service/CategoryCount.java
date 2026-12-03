package hr.algebra.sitelog.report.service;

import hr.algebra.sitelog.incident.domain.IncidentCategory;

/** Incidents of one category in the period. */
public record CategoryCount(IncidentCategory category, long count) {
}
