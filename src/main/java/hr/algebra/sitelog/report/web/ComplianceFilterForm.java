package hr.algebra.sitelog.report.web;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

import hr.algebra.sitelog.common.validation.Chronological;

/**
 * Filters of the compliance report (Site, From, To of Figma 27; From, To on the site tab, Figma 33),
 * bound from the GET query string so a filtered report can be bookmarked or shared. Every field
 * is optional: empty dates take the defaults of {@code CompliancePeriod} (the last 30 days).
 * The order of the dates is checked here (message next to "To"); the one-year limit needs no
 * form rule because the service checks it for the screen and the API alike.
 */
@Chronological(before = "from", after = "to", message = "{validation.report.period.order}")
public class ComplianceFilterForm {

	/** {@code null} = every site (global report only; the site tab takes the site from the URL). */
	private Long siteId;

	@DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	private LocalDate from;

	@DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	private LocalDate to;

	public Long getSiteId() {
		return siteId;
	}

	public void setSiteId(Long siteId) {
		this.siteId = siteId;
	}

	public LocalDate getFrom() {
		return from;
	}

	public void setFrom(LocalDate from) {
		this.from = from;
	}

	public LocalDate getTo() {
		return to;
	}

	public void setTo(LocalDate to) {
		this.to = to;
	}

}
