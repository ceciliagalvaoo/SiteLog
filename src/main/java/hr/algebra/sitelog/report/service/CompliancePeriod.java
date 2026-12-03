package hr.algebra.sitelog.report.service;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * The report period: whole days {@code from} to {@code to}, both included, in the sites' time zone.
 *
 * <p>Defaults: no {@code to} = today; no {@code from} = the {@value #DEFAULT_DAYS} days ending on
 * {@code to}. Limits: {@code from <= to} and at most {@value #MAX_DAYS} days - one calendar year
 * (leap year included), the longest period an inspector reviews (annual safety report), and it
 * keeps every query of the report bounded to one year of rows.
 */
public record CompliancePeriod(LocalDate from, LocalDate to) {

	public static final int DEFAULT_DAYS = 30;

	public static final int MAX_DAYS = 366;

	static final String ORDER_KEY = "validation.report.period.order";

	static final String TOO_LONG_KEY = "validation.report.period.tooLong";

	/** Applies the defaults and the limits; throws {@link InvalidReportPeriodException} (400) otherwise. */
	public static CompliancePeriod resolve(LocalDate from, LocalDate to, LocalDate today) {
		LocalDate end = to != null ? to : today;
		LocalDate start = from != null ? from : end.minusDays(DEFAULT_DAYS - 1L);
		if (start.isAfter(end)) {
			throw new InvalidReportPeriodException("to", ORDER_KEY);
		}
		CompliancePeriod period = new CompliancePeriod(start, end);
		if (period.days() > MAX_DAYS) {
			throw new InvalidReportPeriodException("from", TOO_LONG_KEY);
		}
		return period;
	}

	/** Number of days, both ends included. */
	public long days() {
		return ChronoUnit.DAYS.between(from, to) + 1;
	}

	/** First instant of the period (midnight of {@code from} in the zone). */
	public Instant start(ZoneId zone) {
		return from.atStartOfDay(zone).toInstant();
	}

	/** First instant after the period (midnight of the day after {@code to}). */
	public Instant endExclusive(ZoneId zone) {
		return to.plusDays(1).atStartOfDay(zone).toInstant();
	}

	/**
	 * Working days (Monday to Friday) from {@code start} to {@code end}, both included; 0 when
	 * {@code start} is after {@code end}. At most 366 iterations (the period limit).
	 */
	static long workingDays(LocalDate start, LocalDate end) {
		long count = 0;
		for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
			DayOfWeek dayOfWeek = day.getDayOfWeek();
			if (dayOfWeek != DayOfWeek.SATURDAY && dayOfWeek != DayOfWeek.SUNDAY) {
				count++;
			}
		}
		return count;
	}

}
