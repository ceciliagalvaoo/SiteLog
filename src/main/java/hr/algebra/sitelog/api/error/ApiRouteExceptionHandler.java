package hr.algebra.sitelog.api.error;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import hr.algebra.sitelog.api.security.ApiRequests;
import jakarta.servlet.http.HttpServletRequest;

/**
 * ProblemDetail for {@code /api/**} requests that never reach an API controller: an unknown
 * path (404) or a known path with the wrong HTTP method (405).
 *
 * <p>Why a second advice: {@link ApiExceptionHandler} is scoped to the controllers of
 * {@code hr.algebra.sitelog.api}, and Spring applies a scoped advice only when the handler of the
 * request is one of them. These two errors happen while Spring is still looking for the
 * handler: there is none (405) or it is the static-resource handler (404), so the scoped
 * advice is skipped and Spring Boot's {@code /error} answered with its own JSON instead of
 * {@code application/problem+json}.
 *
 * <p>This advice has no scope, so it sees those errors for every URL, and decides by path:
 * <ul>
 * <li>{@code /api/**} (the same matcher as the security chain): ProblemDetail with the usual
 * members (type, title, status, detail in the {@code lang} cookie's language, instance, code).</li>
 * <li>anything else (the screens): the exception is re-thrown. Spring treats an
 * {@code @ExceptionHandler} that re-throws the exception it received as "not handled" and goes on
 * with its default resolver, so the screens still get the HTML error pages, exactly as before.</li>
 * </ul>
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ApiRouteExceptionHandler {

	static final String ROUTE_NOT_FOUND_KEY = "error.api.routeNotFound";

	static final String METHOD_NOT_ALLOWED_KEY = "error.api.methodNotAllowed";

	private final MessageSource messages;

	public ApiRouteExceptionHandler(MessageSource messages) {
		this.messages = messages;
	}

	/** No controller and no static file for the path (Spring MVC 6.1+ raises NoResourceFoundException). */
	@ExceptionHandler({ NoResourceFoundException.class, NoHandlerFoundException.class })
	public ResponseEntity<ProblemDetail> routeNotFound(Exception ex, HttpServletRequest request) throws Exception {
		requireApi(ex, request);
		return problem(HttpStatus.NOT_FOUND, ROUTE_NOT_FOUND_KEY, request, new HttpHeaders());
	}

	/** The path exists for other methods; {@code Allow} lists them (RFC 9110, section 15.5.6). */
	@ExceptionHandler(HttpRequestMethodNotSupportedException.class)
	public ResponseEntity<ProblemDetail> methodNotAllowed(HttpRequestMethodNotSupportedException ex,
			HttpServletRequest request) throws Exception {
		requireApi(ex, request);
		Set<HttpMethod> allowed = ex.getSupportedHttpMethods();
		HttpHeaders headers = new HttpHeaders();
		if (allowed != null && !allowed.isEmpty()) {
			headers.setAllow(allowed);
		}
		String allowedList = allowed == null ? ""
				: allowed.stream().map(HttpMethod::name).sorted().collect(Collectors.joining(", "));
		return problem(HttpStatus.METHOD_NOT_ALLOWED, METHOD_NOT_ALLOWED_KEY, request, headers, ex.getMethod(),
				allowedList);
	}

	/** Re-throws the exception for a screen URL, which hands it back to Spring's default handling. */
	private static void requireApi(Exception ex, HttpServletRequest request) throws Exception {
		if (!ApiRequests.API.matches(request)) {
			throw ex;
		}
	}

	private ResponseEntity<ProblemDetail> problem(HttpStatus status, String key, HttpServletRequest request,
			HttpHeaders headers, Object... args) {
		Locale locale = LocaleContextHolder.getLocale();
		ProblemDetail body = ProblemDetail.forStatusAndDetail(status, messages.getMessage(key, args, key, locale));
		body.setInstance(URI.create(request.getRequestURI()));
		body.setProperty(ApiExceptionHandler.CODE, key);
		return ResponseEntity.status(status)
			.headers(headers)
			.contentType(MediaType.APPLICATION_PROBLEM_JSON)
			.body(body);
	}

}
