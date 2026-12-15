package hr.algebra.sitelog.api.ai;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

import org.springdoc.core.annotations.ParameterObject;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.service.IncidentDraftReviewService;
import hr.algebra.sitelog.ai.service.IncidentDraftService;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.api.common.ApiPaging;
import hr.algebra.sitelog.api.common.PageResponse;
import hr.algebra.sitelog.api.docs.ApiDocs;
import hr.algebra.sitelog.api.incident.IncidentResponse;
import hr.algebra.sitelog.incident.service.IncidentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * AI incident drafts ({@code /api/v1/incident-drafts}): a site manager's shift note becomes a
 * draft (Claude in the {@code ai} profile, the keyword stub otherwise); the site manager reviews
 * and sends it, a safety supervisor signs it, and only that signature creates an incident. Every
 * rule is in {@link IncidentDraftService} and {@link IncidentDraftReviewService}; this controller
 * maps JSON.
 *
 * <p>Status codes: 201 + Location when something new exists (the draft on create, the incident on
 * accept); 200 with the draft after every other change (the client sees the new status at once);
 * 403 when the draft is not the caller's business (role, another site, a supervisor on a draft
 * the manager never sent), 409 when it was but the status moved on (already sent, closed, a
 * second click), 422 when a rule refuses a value.
 *
 * <p><b>Accept answers 201 + Location of the incident</b>, not 200 with the draft: the call
 * creates a new resource, the incident, exactly like {@code POST /sites/{id}/incidents}, so the
 * client is told where it is and gets it in the body. The draft's new state (ACCEPTED,
 * {@code incidentId}) is a {@code GET} away.
 */
@RestController
@RequestMapping("/api/v1/incident-drafts")
@Tag(name = "Incident drafts", description = """
		AI-assisted reporting: a free-text shift note becomes a structured incident draft (severity, \
		category, affected crews, immediate action). A draft is never an incident. Two people review it: \
		first the SITE_MANAGER of the site (status MANAGER_REVIEW), who was there - he corrects the AI and \
		fills in title, description, time and, for HIGH / CRITICAL, root cause, witnesses, medical treatment \
		and authority notified, then sends it (PENDING_REVIEW) or discards it (DISCARDED). Then a \
		SAFETY_SUPERVISOR reviews what was sent, may correct it, rejects it or signs it; signing creates the \
		incident (already SIGNED_OFF, with the AR2 rules of a reported incident). The AI's original proposal \
		is kept unchanged in `aiProposal`. Creating a draft: the SITE_MANAGER of the site, within the daily \
		AI request cap (429 when used up). A provider failure is not an error: the draft is stored with \
		`manualInputReason` for the manager to complete.""")
public class IncidentDraftApiController {

	static final Set<String> SORTABLE = Set.of("createdAt", "status");

	static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");

	private final IncidentDraftService draftService;

	private final IncidentDraftReviewService reviewService;

	private final IncidentService incidentService;

	public IncidentDraftApiController(IncidentDraftService draftService, IncidentDraftReviewService reviewService,
			IncidentService incidentService) {
		this.draftService = draftService;
		this.reviewService = reviewService;
		this.incidentService = incidentService;
	}

	// ---------------------------------------------------------------- create and read

	@PostMapping
	@Operation(summary = "Turn a shift note into a draft", description = """
			Only the SITE_MANAGER of the site. Takes one AI request of the caller's daily cap, then calls \
			the model. The draft is stored as MANAGER_REVIEW - the caller reviews it before anyone else \
			sees it; no supervisor is notified yet. `manualInputReason` is set when the model found no \
			incident, named an unknown crew, answered something unusable, or the provider was down / \
			rate-limited / too slow. The free-text fields are written in the request's language \
			(the `lang` cookie or `?lang=`: en or hr).""")
	@ApiResponse(responseCode = "201", description = "Draft stored; Location points to it",
			headers = @Header(name = "Location", description = "URL of the new draft"))
	@ApiResponse(responseCode = "400", description = "Missing siteId",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Not the site manager of this site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No site with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "422", description = "Blank or too long shift note (nothing is counted)",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.UNPROCESSABLE_SHIFT_NOTE)))
	@ApiResponse(responseCode = "429", description = "Daily AI request cap reached (nothing is stored)",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.TOO_MANY_AI_REQUESTS)))
	public ResponseEntity<IncidentDraftResponse> create(@Validated @RequestBody IncidentDraftCreateRequest request) {
		Locale locale = LocaleContextHolder.getLocale();
		IncidentDraftView draft = draftService.createFromShiftNote(request.siteId(), request.shiftNote(), locale);
		URI location = ServletUriComponentsBuilder.fromCurrentRequest().path("/{id}").buildAndExpand(draft.id()).toUri();
		return ResponseEntity.created(location).body(IncidentDraftResponse.of(draft));
	}

	@GetMapping
	@Operation(summary = "List drafts", description = """
			Any signed-in user. Without `status`: the caller's to-do list - for a SITE_MANAGER his drafts \
			not sent yet (MANAGER_REVIEW, his sites), for everyone else the drafts sent to the supervisors \
			(PENDING_REVIEW and NEEDS_MANUAL_INPUT). With `status`: that status on every site. Optional \
			`siteId`. Paged (`size` at most 100); sortable: createdAt, status; default createdAt descending.""")
	@ApiResponse(responseCode = "200", description = "One page of drafts")
	@ApiResponse(responseCode = "400", description = "Unknown sort property or status",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	public PageResponse<IncidentDraftSummaryResponse> list(@RequestParam(required = false) Long siteId,
			@RequestParam(required = false) IncidentDraftStatus status,
			@ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
		Pageable page = ApiPaging.restrict(pageable, SORTABLE, DEFAULT_SORT);
		return PageResponse.of(draftService.list(siteId, status, page), IncidentDraftSummaryResponse::of);
	}

	@GetMapping("/usage")
	@Operation(summary = "Today's AI request usage of the caller", description = "Used, limit and remaining of the daily cap.")
	@ApiResponse(responseCode = "200", description = "The caller's usage today")
	public AiUsageResponse usage() {
		return AiUsageResponse.of(draftService.usageToday());
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get a draft", description = "Any signed-in user.")
	@ApiResponse(responseCode = "200", description = "The draft")
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	public IncidentDraftResponse get(@PathVariable Long id) {
		return IncidentDraftResponse.of(draftService.get(id));
	}

	// ---------------------------------------------------------------- both reviews

	@PutMapping("/{id}")
	@Operation(summary = "Edit a draft (\"Save draft\")", description = """
			Replaces every value of the draft (a field left out is stored empty); the AI's proposal \
			(`aiProposal`) never changes. Nothing is required yet. Who: the SITE_MANAGER of the draft's \
			site while it is MANAGER_REVIEW (it stays MANAGER_REVIEW), a SAFETY_SUPERVISOR once it is sent \
			(complete severity, category and immediate action -> PENDING_REVIEW, otherwise \
			NEEDS_MANUAL_INPUT). No incident is created.""")
	@ApiResponse(responseCode = "200", description = "The edited draft")
	@ApiResponse(responseCode = "400", description = "Invalid fields",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Neither the site manager of the draft's site nor a safety supervisor "
			+ "(and a safety supervisor only once the draft is sent)",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "No longer in the caller's hands: the manager on a draft already "
			+ "sent, or a closed draft",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = {
					@ExampleObject(name = "alreadySent", value = ApiDocs.CONFLICT_DRAFT_ALREADY_SENT),
					@ExampleObject(name = "closed", value = ApiDocs.CONFLICT_DRAFT_DECIDED) }))
	@ApiResponse(responseCode = "422", description = "Unknown or inactive crew, daily log of another site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON))
	public IncidentDraftResponse update(@PathVariable Long id, @Validated @RequestBody IncidentDraftUpdateRequest request) {
		reviewService.update(id, request.toEdit());
		return IncidentDraftResponse.of(draftService.get(id));
	}

	// ---------------------------------------------------------------- site manager

	@PostMapping("/{id}/submit")
	@Operation(summary = "Send a draft to the safety supervisors", description = """
			Only the SITE_MANAGER of the draft's site, only while MANAGER_REVIEW. With a body, the values \
			are stored first (as PUT); without one, the stored values are sent. The draft is checked with \
			the rules of signing, the same as the manual incident form: title, time, severity, category, \
			description and immediate action are required, the time is not in the future, and HIGH / \
			CRITICAL need root cause, witnesses, medical treatment and authority notified (422 lists the \
			missing ones). Then PENDING_REVIEW, with `submittedByName` / `submittedAt`, and every active \
			safety supervisor is notified. On any refusal nothing is stored.""")
	@ApiResponse(responseCode = "200", description = "The sent draft (PENDING_REVIEW)")
	@ApiResponse(responseCode = "400", description = "Invalid fields",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Not the site manager of the draft's site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "Already sent or closed",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.CONFLICT_DRAFT_ALREADY_SENT)))
	@ApiResponse(responseCode = "422", description = "A required field is missing (HIGH / CRITICAL: the four investigation "
			+ "fields), future date, inactive crew, daily log of another site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.UNPROCESSABLE_DRAFT_SEVERITY)))
	public IncidentDraftResponse submit(@PathVariable Long id,
			@Validated @RequestBody(required = false) IncidentDraftUpdateRequest request) {
		reviewService.submit(id, request == null ? null : request.toEdit());
		return IncidentDraftResponse.of(draftService.get(id));
	}

	@PostMapping("/{id}/discard")
	@Operation(summary = "Discard a draft that was not sent", description = """
			Only the SITE_MANAGER of the draft's site, only while MANAGER_REVIEW. DISCARDED (the manager is \
			recorded as `reviewedByName`); no supervisor ever had to look at it. The draft is kept, not \
			deleted, and the action is audited.""")
	@ApiResponse(responseCode = "200", description = "The discarded draft")
	@ApiResponse(responseCode = "403", description = "Not the site manager of the draft's site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "Already sent or closed",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.CONFLICT_DRAFT_ALREADY_SENT)))
	public IncidentDraftResponse discard(@PathVariable Long id) {
		reviewService.discard(id);
		return IncidentDraftResponse.of(draftService.get(id));
	}

	// ---------------------------------------------------------------- safety supervisor

	@PostMapping("/{id}/reject")
	@Operation(summary = "Reject a draft", description = "SAFETY_SUPERVISOR only, sent drafts only. REJECTED; no incident.")
	@ApiResponse(responseCode = "200", description = "The rejected draft")
	@ApiResponse(responseCode = "403", description = "Not a safety supervisor, or the draft was never sent by the site manager",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "Already closed (e.g. a second click)",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.CONFLICT_DRAFT_DECIDED)))
	public IncidentDraftResponse reject(@PathVariable Long id) {
		reviewService.reject(id);
		return IncidentDraftResponse.of(draftService.get(id));
	}

	@PostMapping("/{id}/accept")
	@Operation(summary = "Sign a draft and create the incident", description = """
			SAFETY_SUPERVISOR only, sent drafts only. Send the values to sign - normally the ones the site \
			manager sent (GET the draft), corrected where needed. In one transaction: the incident is created from the \
			signed values (status SIGNED_OFF, signed by the caller, reported by the author of the note) and \
			the draft becomes ACCEPTED with its `incidentId`. Same rules as reporting: HIGH / CRITICAL need \
			root cause, witnesses, medical treatment and authority notified (422 lists the missing ones), \
			no future date, active crews, a daily log of the same site. On any refusal nothing is stored.""")
	@ApiResponse(responseCode = "201", description = "Incident created; Location points to the incident, the body is the incident",
			headers = @Header(name = "Location", description = "URL of the new incident"))
	@ApiResponse(responseCode = "400", description = "Invalid fields",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.BAD_REQUEST)))
	@ApiResponse(responseCode = "403", description = "Not a safety supervisor, or the draft was never sent by the site manager",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.FORBIDDEN)))
	@ApiResponse(responseCode = "404", description = "No draft with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	@ApiResponse(responseCode = "409", description = "Already closed (e.g. a second click)",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.CONFLICT_DRAFT_DECIDED)))
	@ApiResponse(responseCode = "422", description = "Missing HIGH / CRITICAL fields, future date, inactive crew, daily log of another site",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.UNPROCESSABLE_DRAFT_SEVERITY)))
	public ResponseEntity<IncidentResponse> accept(@PathVariable Long id,
			@Validated @RequestBody IncidentDraftAcceptRequest request) {
		Long incidentId = reviewService.accept(id, request.toAcceptance());
		URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
			.path("/api/v1/incidents/{id}")
			.buildAndExpand(incidentId)
			.toUri();
		return ResponseEntity.created(location).body(IncidentResponse.of(incidentService.getDetail(incidentId)));
	}

}
