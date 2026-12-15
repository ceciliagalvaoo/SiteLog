package hr.algebra.sitelog.site.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.common.exception.DeletionNotAllowedException;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.repository.CorrectiveActionRepository;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.site.repository.SiteRepository;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.UserOption;

/**
 * Site management (Admin) and the site pages.
 *
 * <p>Authorization: every signed-in user reads all sites; create / update / delete and the
 * manager options of the site form are Admin only ({@code @PreAuthorize}).
 *
 * <p>Delete rule (decided 07/11, ADR-0001 item 3): a site can only be deleted while it has no
 * daily logs, incidents or AI incident drafts. Otherwise it holds records and is finished by
 * setting an end date instead. The foreign keys ({@code ON DELETE RESTRICT}) refuse the delete
 * anyway; checking first gives the user a clear message instead of a constraint error.
 */
// Defaults for every method: read-only transaction, signed-in user; write methods override both.
@Service
@Transactional(readOnly = true)
@PreAuthorize("isAuthenticated()")
public class SiteService {

	// Message keys of the errors this service raises; the web and API layers translate them.
	public static final String CODE_DUPLICATE = "validation.site.code.duplicate";

	public static final String MANAGER_INVALID = "validation.site.manager.invalid";

	public static final String DELETE_BLOCKED = "site.flash.deleteBlocked";

	public static final String START_AFTER_RECORDS = "validation.site.startDate.afterRecords";

	public static final String END_BEFORE_RECORDS = "validation.site.endDate.beforeRecords";

	private static final EnumSet<LogStatus> AWAITING_SIGN_OFF = EnumSet.of(LogStatus.DRAFT, LogStatus.REOPENED);

	private static final EnumSet<IncidentStatus> OPEN_INCIDENT = EnumSet.of(IncidentStatus.REPORTED,
			IncidentStatus.UNDER_REVIEW);

	private static final EnumSet<CorrectiveActionStatus> OPEN_ACTION = EnumSet.of(CorrectiveActionStatus.OPEN,
			CorrectiveActionStatus.OVERDUE);

	// Repositories (data access), injected through the constructor.
	private final SiteRepository sites;

	private final AppUserRepository users;

	private final DailyLogRepository dailyLogs;

	private final IncidentRepository incidents;

	private final CorrectiveActionRepository correctiveActions;

	private final Clock clock;

	public SiteService(SiteRepository sites, AppUserRepository users, DailyLogRepository dailyLogs,
			IncidentRepository incidents, CorrectiveActionRepository correctiveActions, Clock clock) {
		this.sites = sites;
		this.users = users;
		this.dailyLogs = dailyLogs;
		this.incidents = incidents;
		this.correctiveActions = correctiveActions;
		this.clock = clock;
	}

	// Read methods run in the class-level read-only transaction and return DTOs, never entities.
	/** Sites list with an optional text filter on code or name; the manager is fetched in the same query. */
	public Page<SiteListItem> list(String filter, Pageable pageable) {
		Page<Site> page = (filter == null || filter.isBlank())
				? sites.findAllWithManager(pageable)
				: sites.searchWithManager(filter.trim(), pageable);
		LocalDate today = LocalDate.now(clock);
		// Entity -> DTO inside the transaction, so nothing lazy is touched after it ends (open-in-view is off).
		return page.map(site -> new SiteListItem(site.getId(), site.getCode(), site.getName(), site.getAddress(),
				site.getStartDate(), site.getEndDate(), site.getManager().getFullName(), isFinished(site, today)));
	}

	/**
	 * Sites list with the text filter and the "Project status" filter (Active / Finished).
	 * {@link SiteStatusFilter#ALL} is the same as {@link #list(String, Pageable)}.
	 */
	public Page<SiteListItem> list(String filter, SiteStatusFilter status, Pageable pageable) {
		if (status == null || status == SiteStatusFilter.ALL) {
			return list(filter, pageable);
		}
		LocalDate today = LocalDate.now(clock);
		String text = filter == null ? "" : filter.trim();
		return sites.searchByStatusWithManager(text, status.name(), today, pageable)
			.map(site -> new SiteListItem(site.getId(), site.getCode(), site.getName(), site.getAddress(),
					site.getStartDate(), site.getEndDate(), site.getManager().getFullName(),
					isFinished(site, today)));
	}

	public SiteDetails get(Long id) {
		// Unknown id -> NotFoundException (404 page on screens, ProblemDetail 404 in the API).
		Site site = sites.findWithManagerById(id).orElseThrow(() -> new NotFoundException(Site.class, id));
		return new SiteDetails(site.getId(), site.getCode(), site.getName(), site.getAddress(),
				site.getDescription(), site.getStartDate(), site.getEndDate(), site.getManager().getId(),
				site.getManager().getFullName(), isFinished(site, LocalDate.now(clock)),
				dailyLogs.countBySite_Id(id),
				AWAITING_SIGN_OFF.stream().mapToLong(status -> dailyLogs.countBySite_IdAndStatus(id, status)).sum(),
				incidents.countBySite_IdAndStatusIn(id, OPEN_INCIDENT),
				correctiveActions.countByIncident_Site_IdAndStatusIn(id, OPEN_ACTION),
				dailyLogs.findLastLogDateBySiteId(id).orElse(null));
	}

	/**
	 * Counters of the site tab bar, the same on the overview, the incidents tab and the compliance
	 * tab: every daily log and every incident of the site (two {@code count} queries, independent
	 * of any list filter). Any signed-in user, like the pages that show them.
	 */
	public SiteTabCounts tabCounts(Long siteId) {
		return new SiteTabCounts(dailyLogs.countBySite_Id(siteId), incidents.countBySite_Id(siteId));
	}

	/** The site without KPIs (header of the daily log pages). */
	public SiteListItem getSummary(Long id) {
		Site site = sites.findWithManagerById(id).orElseThrow(() -> new NotFoundException(Site.class, id));
		return new SiteListItem(site.getId(), site.getCode(), site.getName(), site.getAddress(), site.getStartDate(),
				site.getEndDate(), site.getManager().getFullName(), isFinished(site, LocalDate.now(clock)));
	}

	// Authorization with a bean: @siteAccess.canManageSite(#siteId) = only the manager of this site.
	/**
	 * The site header of the "New daily log" form and its row actions (add / remove a work entry
	 * or crew row without saving): only for the site manager of this site, the same rule as
	 * {@code DailyLogService.create}, so the form is not even shown to anyone else (403).
	 */
	@PreAuthorize("hasRole('SITE_MANAGER') and @siteAccess.canManageSite(#siteId)")
	public SiteListItem getSummaryForNewLog(Long siteId) {
		return getSummary(siteId);
	}

	// ADMIN only: this is also why a non-admin gets 403 on GET /sites/new.
	/** Active users with the SITE_MANAGER role, offered in the site form (Admin only). */
	@PreAuthorize("hasRole('ADMIN')")
	public List<UserOption> managerOptions() {
		return users.findByRole_NameAndActiveTrueOrderByFullNameAsc(RoleName.SITE_MANAGER).stream()
			.map(user -> new UserOption(user.getId(), user.getFullName(), user.getEmail()))
			.toList();
	}

	// Only ADMIN may create; the transaction starts here and commits when the method returns.
	@PreAuthorize("hasRole('ADMIN')")
	@Transactional
	public Long create(SiteCommand command) {
		if (sites.existsByCodeIgnoreCase(command.code())) {
			// Second validation layer: a rule that needs the database (uk_site_code is the third).
			throw new InvalidFieldException("code", CODE_DUPLICATE);
		}
		// The entity is created only inside the service; save() issues the INSERT, committed when the method returns.
		Site site = new Site(command.code(), command.name(), command.address(), command.startDate(),
				loadManager(command.managerId()));
		site.setDescription(command.description());
		site.setEndDate(command.endDate());
		return sites.save(site).getId();
	}

	// Update: no save() needed. The loaded entity is managed, so its changes are written at commit (dirty checking).
	@PreAuthorize("hasRole('ADMIN')")
	@Transactional
	public void update(Long id, SiteCommand command) {
		Site site = sites.findById(id).orElseThrow(() -> new NotFoundException(Site.class, id));
		// Same duplicate check, ignoring this site itself.
		if (sites.existsByCodeIgnoreCaseAndIdNot(command.code(), id)) {
			throw new InvalidFieldException("code", CODE_DUPLICATE);
		}
		// A changed period must still cover the site's existing logs and incidents.
		if (!command.startDate().equals(site.getStartDate())
				|| !Objects.equals(command.endDate(), site.getEndDate())) {
			requirePeriodCoversRecords(id, command.startDate(), command.endDate());
		}
		// Copy every field from the command; a new site field is added here and in create().
		site.setCode(command.code());
		site.setName(command.name());
		site.setAddress(command.address());
		site.setDescription(command.description());
		site.setStartDate(command.startDate());
		site.setEndDate(command.endDate());
		site.setManager(loadManager(command.managerId()));
	}

	// Delete: only a site without logs, incidents or AI drafts; otherwise the user sets an end date.
	@PreAuthorize("hasRole('ADMIN')")
	@Transactional
	public void delete(Long id) {
		Site site = sites.findById(id).orElseThrow(() -> new NotFoundException(Site.class, id));
		if (dailyLogs.existsBySite_Id(id) || incidents.existsBySite_Id(id) || sites.existsIncidentDraftBySiteId(id)) {
			throw new DeletionNotAllowedException(DELETE_BLOCKED, "site " + id + " has records");
		}
		// The foreign keys (ON DELETE RESTRICT) would refuse it anyway; checking first gives a clear message.
		sites.delete(site);
	}

	/**
	 * A changed period must still contain every daily log and incident of the site: the start
	 * date cannot move after the earliest record, the end date not before the latest one (the
	 * same rule {@code DailyLogService} and {@code IncidentService} apply to new records). Only
	 * checked when the period changes, so renaming a site never fails because of records written
	 * before this rule existed. {@code trg_site_period} (V15) repeats it for daily logs.
	 */
	private void requirePeriodCoversRecords(Long siteId, LocalDate startDate, LocalDate endDate) {
		ZoneId zone = clock.getZone();
		Optional<LocalDate> firstIncident = incidents.findFirstOccurredAtBySiteId(siteId)
			.map(at -> LocalDate.ofInstant(at, zone));
		Optional<LocalDate> lastIncident = incidents.findLastOccurredAtBySiteId(siteId)
			.map(at -> LocalDate.ofInstant(at, zone));
		Optional<LocalDate> earliest = Stream.of(dailyLogs.findFirstLogDateBySiteId(siteId), firstIncident)
			.flatMap(Optional::stream)
			.min(Comparator.naturalOrder());
		Optional<LocalDate> latest = Stream.of(dailyLogs.findLastLogDateBySiteId(siteId), lastIncident)
			.flatMap(Optional::stream)
			.max(Comparator.naturalOrder());
		if (earliest.isPresent() && startDate.isAfter(earliest.get())) {
			throw new InvalidFieldException("startDate", START_AFTER_RECORDS);
		}
		if (endDate != null && latest.isPresent() && endDate.isBefore(latest.get())) {
			throw new InvalidFieldException("endDate", END_BEFORE_RECORDS);
		}
	}

	// Second layer for the manager: must exist, be active and have the SITE_MANAGER role.
	/** The manager must be an active SITE_MANAGER (a CHECK constraint cannot look at another table). */
	private AppUser loadManager(Long managerId) {
		return users.findById(managerId)
			.filter(AppUser::isActive)
			.filter(user -> user.getRole().getName() == RoleName.SITE_MANAGER)
			.orElseThrow(() -> new InvalidFieldException("managerId", MANAGER_INVALID));
	}

	/** A site is finished once its end date is reached; a future end date is only planned. */
	static boolean isFinished(Site site, LocalDate today) {
		return site.getEndDate() != null && !site.getEndDate().isAfter(today);
	}

}
