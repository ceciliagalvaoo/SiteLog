package hr.algebra.sitelog.common.web;

import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import hr.algebra.sitelog.ai.service.AiRequestLimitExceededException;
import hr.algebra.sitelog.common.exception.DeletionNotAllowedException;
import hr.algebra.sitelog.common.exception.DomainException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.LogLockedException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.incident.domain.Incident;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns domain and persistence exceptions thrown on SCREENS into pages or flash messages
 * (the REST API gets its own {@code @RestControllerAdvice} with {@code ProblemDetail} in M3).
 *
 * <ul>
 * <li>Stale version / concurrent commit -> <b>409</b> page {@code error/409} with the flash
 * "This daily log was changed by someone else. Reload and try again." and a reload link.</li>
 * <li>Locked (signed-off) log -> redirect to the log detail with an error flash (PRG).</li>
 * <li>Invalid workflow step, refused delete, HIGH / CRITICAL incident missing its required
 * fields at a workflow step (AR2) -> redirect back with an error flash.</li>
 * <li>Not found -> <b>404</b> page {@code error/404}.</li>
 * <li>Database rule caught only by a constraint or the lock trigger -> <b>409</b> page.</li>
 * </ul>
 * Error pages never show stack traces ({@code server.error.include-stacktrace=never}).
 */
// Central error handling for every @Controller: each @ExceptionHandler maps one exception to what the user sees.
// Only for @Controller (HTML screens); the REST API has its own handler (ApiExceptionHandler, ProblemDetail).
@ControllerAdvice(annotations = Controller.class)
public class WebExceptionHandler {

	// Error views and the message keys they show (translated in messages*.properties).
	static final String CONFLICT_VIEW = "error/409";

	static final String NOT_FOUND_VIEW = "error/404";

	static final String CONFLICT_KEY = "dailyLog.flash.conflict";

	static final String INCIDENT_CONFLICT_KEY = "incident.flash.conflict";

	static final String LOCKED_KEY = "dailyLog.flash.locked";

	static final String DATA_CONFLICT_KEY = "error.conflict.data";

	/** Message of the V3 lock trigger ({@code RAISE EXCEPTION ... MESSAGE = 'daily_log_locked'}). */
	static final String LOCK_TRIGGER_MESSAGE = "daily_log_locked";

	/** SQLSTATE of the V3 lock trigger ({@code ERRCODE = 'P0001'}, PostgreSQL's raise_exception). */
	static final String LOCK_TRIGGER_SQLSTATE = "P0001";

	private static final Logger LOG = LoggerFactory.getLogger(WebExceptionHandler.class);

	// Two users saved the same record: 409 page with a reload link.
	@ExceptionHandler(ObjectOptimisticLockingFailureException.class)
	public ModelAndView optimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
		// Logged at INFO: a conflict is an expected outcome, not a bug.
		LOG.info("Optimistic lock conflict on {} {}", ex.getPersistentClassName(), ex.getIdentifier());
		// Reload link points to the record that changed, so the user sees the newer version.
		if (Incident.class.getName().equals(ex.getPersistentClassName()) && ex.getIdentifier() != null) {
			return conflictPage(INCIDENT_CONFLICT_KEY, "/incidents/" + ex.getIdentifier());
		}
		String reloadUrl = DailyLog.class.getName().equals(ex.getPersistentClassName()) && ex.getIdentifier() != null
				? "/daily-logs/" + ex.getIdentifier()
				: refererOr(request, "/sites");
		return conflictPage(CONFLICT_KEY, reloadUrl);
	}

	// A write on a signed-off (locked) daily log: back to the log with a red message (AR1).
	@ExceptionHandler(LogLockedException.class)
	public String logLocked(LogLockedException ex, RedirectAttributes redirect) {
		Flash.error(redirect, ex.getMessageKey());
		return "redirect:/daily-logs/" + ex.getDailyLogId();
	}

	// Business rule refused by a service: red flash message and back to the previous page.
	@ExceptionHandler({ InvalidTransitionException.class, DeletionNotAllowedException.class,
			MissingSeverityFieldsException.class, AiRequestLimitExceededException.class })
	public String businessRule(DomainException ex, HttpServletRequest request,
			RedirectAttributes redirect) {
		// Message key + arguments, translated by the layout's flash fragment.
		Flash.error(redirect, ex.getMessageKey(), ex.getArgs());
		// Back to the page the request came from, only if it is a local path (no open redirect).
		return SafeRedirects.back(request, "/sites");
	}

	// Unknown id: own 404 page with a translated message.
	@ExceptionHandler(NotFoundException.class)
	public ModelAndView notFound(NotFoundException ex) {
		// ModelAndView = view + model + HTTP status: here the real 404 status, not a 200 page.
		ModelAndView page = new ModelAndView(NOT_FOUND_VIEW);
		page.setStatus(HttpStatus.NOT_FOUND);
		page.addObject("errorMessage", ex.getMessageKey());
		return page;
	}

	/**
	 * Second line of defence: a rule the service did not catch but the database did (unique or
	 * check constraint, or the lock trigger on a signed-off log). Anything else is re-thrown and
	 * ends on the generic error page.
	 */
	// Last line of defence: a constraint or the lock trigger rejected the write in the database.
	@ExceptionHandler(DataAccessException.class)
	public ModelAndView dataAccess(DataAccessException ex, HttpServletRequest request) throws DataAccessException {
		// The database error text is only logged, never shown to the user.
		Throwable root = NestedExceptionUtils.getMostSpecificCause(ex);
		String message = root.getMessage() == null ? "" : root.getMessage();
		if (isLockTrigger(ex)) {
			LOG.warn("Lock trigger rejected a write the service did not stop: {}", message);
			return conflictPage(LOCKED_KEY, refererOr(request, "/sites"));
		}
		if (ex instanceof DataIntegrityViolationException) {
			LOG.warn("Constraint violation: {}", message);
			return conflictPage(DATA_CONFLICT_KEY, refererOr(request, "/sites"));
		}
		// Not a constraint: re-thrown, ends on the generic 500 page (no stack trace, include-stacktrace: never).
		throw ex;
	}

	/**
	 * True when the cause chain holds the {@link SQLException} raised by the V3 lock trigger:
	 * SQLSTATE {@code P0001} <b>and</b> the {@code daily_log_locked} message. The SQLSTATE alone is
	 * shared by every {@code RAISE EXCEPTION} (V5 uses it for {@code audit_append_only}), the message
	 * alone could appear in any text, so both must match.
	 */
	static boolean isLockTrigger(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
			if (cause instanceof SQLException sql && LOCK_TRIGGER_SQLSTATE.equals(sql.getSQLState())
					&& sql.getMessage() != null && sql.getMessage().contains(LOCK_TRIGGER_MESSAGE)) {
				return true;
			}
		}
		return false;
	}

	// The 409 page: status CONFLICT, the message as a flash-style error and a reload link.
	private static ModelAndView conflictPage(String messageKey, String reloadUrl) {
		ModelAndView page = new ModelAndView(CONFLICT_VIEW);
		page.setStatus(HttpStatus.CONFLICT);
		// rendered by the layout's flash stack like a flash message after a redirect
		page.addObject(Flash.ERROR, messageKey);
		page.addObject("reloadUrl", reloadUrl);
		return page;
	}

	private static String refererOr(HttpServletRequest request, String fallback) {
		return SafeRedirects.back(request, fallback).substring("redirect:".length());
	}

}
