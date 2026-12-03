package hr.algebra.sitelog.report.service;

import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.report.repository.IncidentCount;

/**
 * Incidents of the period by severity, status and category (cards "Incidents by severity" and
 * "Incidents by category" of Figma 27 / 33).
 *
 * @param bySeverity every severity, LOW to CRITICAL, zeros included
 * @param byStatus   every workflow status, REPORTED to CLOSED, zeros included
 * @param byCategory only the categories that occurred, most frequent first
 * @param open       REPORTED or UNDER_REVIEW (still being worked on)
 */
public record IncidentSummary(long total, long open, Map<Severity, Long> bySeverity,
		Map<IncidentStatus, Long> byStatus, List<CategoryCount> byCategory) {

	/** Adds up the {@code GROUP BY severity, category, status} rows per dimension. */
	static IncidentSummary of(List<IncidentCount> rows) {
		Map<Severity, Long> bySeverity = zeros(Severity.class);
		Map<IncidentStatus, Long> byStatus = zeros(IncidentStatus.class);
		Map<IncidentCategory, Long> byCategory = zeros(IncidentCategory.class);
		long total = 0;
		long open = 0;
		for (IncidentCount row : rows) {
			bySeverity.merge(row.severity(), row.count(), Long::sum);
			byStatus.merge(row.status(), row.count(), Long::sum);
			byCategory.merge(row.category(), row.count(), Long::sum);
			total += row.count();
			if (row.status().isOpen()) {
				open += row.count();
			}
		}
		List<CategoryCount> categories = byCategory.entrySet()
			.stream()
			.filter(entry -> entry.getValue() > 0)
			.map(entry -> new CategoryCount(entry.getKey(), entry.getValue()))
			.sorted(Comparator.comparingLong(CategoryCount::count).reversed())
			.toList();
		return new IncidentSummary(total, open, Collections.unmodifiableMap(bySeverity),
				Collections.unmodifiableMap(byStatus), categories);
	}

	private static <E extends Enum<E>> Map<E, Long> zeros(Class<E> type) {
		Map<E, Long> map = new EnumMap<>(type);
		for (E value : type.getEnumConstants()) {
			map.put(value, 0L);
		}
		return map;
	}

}
