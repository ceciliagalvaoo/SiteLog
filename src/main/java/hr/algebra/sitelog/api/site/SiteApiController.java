package hr.algebra.sitelog.api.site;

import java.net.URI;
import java.util.Set;

import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import hr.algebra.sitelog.api.common.ApiPaging;
import hr.algebra.sitelog.api.common.PageResponse;
import hr.algebra.sitelog.api.docs.ApiDocs;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.site.service.SiteStatusFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

// @RestController = @Controller + @ResponseBody: return values are written as JSON, not view names.
// Same SiteService as the screens: the rules and @PreAuthorize are shared by the web and the API.
// @Tag / @Operation / @ApiResponse only document the endpoint in Swagger UI (springdoc), no behaviour.
/**
 * {@code /api/v1/sites}: the root of the aggregate. Thin like the screen controller: request
 * record -> {@code SiteCommand} -> {@link SiteService} -> response record. The service decides
 * everything else: Admin-only writes ({@code @PreAuthorize} -> 403), unique code and active
 * manager (-> 422), delete only without records (-> 409), not found (-> 404).
 */
@RestController
@RequestMapping("/api/v1/sites")
@Tag(name = "Sites", description = "Construction sites (root of the aggregate). Reading: any signed-in user; writing: ADMIN.")
public class SiteApiController {

	// Sort whitelist of the API list (an unknown property -> 400 ProblemDetail).
	static final Set<String> SORTABLE = Set.of("code", "name", "startDate");

	private final SiteService siteService;

	public SiteApiController(SiteService siteService) {
		this.siteService = siteService;
	}

	// GET /api/v1/sites?q=&status=&page=&size=&sort=: a JSON page of response DTOs.
	@GetMapping
	@Operation(summary = "List sites", description = """
			Paged and sorted (`?page=0&size=20&sort=name,asc`; size at most 100; sortable: code, name, \
			startDate; default name). Optional filters: `q` (code or name contains, case-insensitive) and \
			`status` (ALL, ACTIVE, FINISHED).""")
	@ApiResponse(responseCode = "200", description = "One page of sites")
	@ApiResponse(responseCode = "400", description = "Unknown sort property or status value",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	public PageResponse<SiteSummaryResponse> list(
			@Parameter(description = "Text contained in the code or name") @RequestParam(required = false) String q,
			@Parameter(description = "Project status") @RequestParam(defaultValue = "ALL") SiteStatusFilter status,
			@ParameterObject @PageableDefault(size = 20, sort = "name") Pageable pageable) {
		// Same idea as Pages.restrict on the screens: size capped, sort whitelisted.
		Pageable page = ApiPaging.restrict(pageable, SORTABLE, Sort.by("name"));
		// PageResponse: our own JSON shape for a page (content + page metadata), not Spring's Page.
		return PageResponse.of(siteService.list(q, status, page), SiteSummaryResponse::of);
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get a site", description = "The site, its manager and the overview counters.")
	@ApiResponse(responseCode = "200", description = "The site")
	@ApiResponse(responseCode = "404", description = "No site with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	// Unknown id -> NotFoundException -> 404 ProblemDetail (ApiExceptionHandler).
	public SiteResponse get(@PathVariable Long id) {
		return SiteResponse.of(siteService.get(id));
	}

	// REST create: 201 with a Location header; the body is a DTO, never the entity.
	@PostMapping
	@Operation(summary = "Create a site", description = "ADMIN only.")
	@ApiResponse(responseCode = "201", description = "Created; Location points to the new site",
			headers = @Header(name = "Location", description = "URL of the new site"))
	@ApiResponse(responseCode = "400", description = "Invalid fields",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Not an ADMIN",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "422", description = "Code already used, or the manager is not an active site manager",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.UNPROCESSABLE_SITE)))
	// @RequestBody: JSON -> SiteRequest record; @Validated: invalid fields -> 400 ProblemDetail with the field errors.
	public ResponseEntity<SiteResponse> create(@Validated @RequestBody SiteRequest request) {
		// Same command as the screen form: SiteRequest.toCommand() -> SiteService.create().
		Long id = siteService.create(request.toCommand());
		// Location header = URL of the new resource.
		URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
			.path("/api/v1/sites/{id}")
			.buildAndExpand(id)
			.toUri();
		return ResponseEntity.created(location).body(SiteResponse.of(siteService.get(id)));
	}

	@PutMapping("/{id}")
	@Operation(summary = "Replace a site", description = "ADMIN only. Every field is replaced (setting endDate finishes the site).")
	@ApiResponse(responseCode = "200", description = "The updated site")
	@ApiResponse(responseCode = "400", description = "Invalid fields",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Not an ADMIN",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No site with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "422", description = """
			Code already used, the manager is not an active site manager, or the new period leaves out \
			existing records (start date after the earliest daily log / incident, end date before the latest)""",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.UNPROCESSABLE_SITE)))
	// PUT replaces every field; the service applies the same rules as the screen (422 for a rule failure).
	public SiteResponse update(@PathVariable Long id, @Validated @RequestBody SiteRequest request) {
		siteService.update(id, request.toCommand());
		return SiteResponse.of(siteService.get(id));
	}

	// REST delete: 204 No Content.
	@DeleteMapping("/{id}")
	@Operation(summary = "Delete a site", description = """
			ADMIN only, and only while the site has no daily logs, incidents or AI drafts; otherwise \
			finish it by setting an end date.""")
	@ApiResponse(responseCode = "204", description = "Deleted")
	@ApiResponse(responseCode = "403", description = "Not an ADMIN",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No site with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "The site holds records",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.CONFLICT_SITE_DELETE)))
	public ResponseEntity<Void> delete(@PathVariable Long id) {
		// Records on the site -> DeletionNotAllowedException -> 409 ProblemDetail.
		siteService.delete(id);
		return ResponseEntity.noContent().build();
	}

}
