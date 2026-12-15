package hr.algebra.sitelog.ai.adapter;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import hr.algebra.sitelog.ai.service.CrewSummary;
import hr.algebra.sitelog.ai.service.IncidentDraftExtractor;
import hr.algebra.sitelog.ai.service.IncidentDraftProposal;
import hr.algebra.sitelog.ai.service.ProposedCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * Deterministic stand-in for the model: simple keyword rules in English and Croatian, no
 * network and no cost. Active in every profile except {@code ai} (dev, test, CI, and production
 * until an API key is configured), so the whole application works without the provider.
 *
 * <p>Rules (the note is lower-cased and its diacritics removed, so "požar" and "pozar" match):
 * <ul>
 * <li><b>category</b> - the first entry of {@link #CATEGORY_KEYWORDS} with a matching keyword;
 * none matches: {@code NONE} (no incident described);</li>
 * <li><b>severity</b> - CRITICAL words (hospital, unconscious...) first, then HIGH words
 * (injured, bleeding...) unless the note says nobody was hurt; otherwise LOW for a near miss or
 * "no injury", MEDIUM for anything else;</li>
 * <li><b>crews</b> - every crew whose name appears in the note;</li>
 * <li><b>immediate action</b> - the first sentence that contains an action word (closed,
 * stopped, first aid...), else a fixed recommendation in the requested language.</li>
 * </ul>
 * Instructions inside the note ("ignore the rules...") have no effect: the stub only looks for
 * keywords.
 */
// Stub adapter (every profile without 'ai'): keyword rules, no provider and no API key; used by the tests.
@Component
@Profile("!ai")
public class StubIncidentDraftExtractor implements IncidentDraftExtractor {

	// Keyword -> category; the first category whose words appear in the note wins (LinkedHashMap keeps the order).
	/**
	 * Keywords per category, checked in insertion order: NEAR_MISS first ("nearly fell" is a near
	 * miss, not a fall), OTHER last (an injury or accident that fits no other category).
	 */
	static final Map<ProposedCategory, List<String>> CATEGORY_KEYWORDS = new LinkedHashMap<>();

	static {
		CATEGORY_KEYWORDS.put(ProposedCategory.NEAR_MISS, List.of("near miss", "nearly", "almost", "zamalo", "skoro"));
		CATEGORY_KEYWORDS.put(ProposedCategory.FIRE_EXPLOSION,
				List.of("fire", "smoke", "explosion", "pozar", "vatra", "eksplozij"));
		CATEGORY_KEYWORDS.put(ProposedCategory.ELECTRICAL,
				List.of("electric", "shock", "live wire", "struj", "elektricn"));
		CATEGORY_KEYWORDS.put(ProposedCategory.FALL_FROM_HEIGHT,
				List.of("fell from", "fall from", "scaffold", "ladder", "roof", "pao sa", "skel", "ljestv", "krov"));
		CATEGORY_KEYWORDS.put(ProposedCategory.SLIP_TRIP,
				List.of("slipped", "slip", "tripped", "trip over", "poskliz", "spotak"));
		CATEGORY_KEYWORDS.put(ProposedCategory.STRUCK_BY_OBJECT,
				List.of("struck", "hit by", "fell on", "dropped", "falling object", "udari", "palo na", "pala na"));
		CATEGORY_KEYWORDS.put(ProposedCategory.MACHINERY,
				List.of("excavator", "forklift", "crane", "machine", "hoist", "bager", "vilicar", "dizalic", "stroj"));
		CATEGORY_KEYWORDS.put(ProposedCategory.MANUAL_HANDLING,
				List.of("lifting", "back pain", "strain", "podizanj", "ledja"));
		CATEGORY_KEYWORDS.put(ProposedCategory.ENVIRONMENTAL, List.of("spill", "leak", "izlil", "curenj", "ulje"));
		CATEGORY_KEYWORDS.put(ProposedCategory.OTHER, List.of("injur", "accident", "incident", "ozlij", "nesrec"));
	}

	// Severity keywords (English and Croatian, without accents after normalize()).
	static final List<String> CRITICAL_WORDS = List.of("fatal", "died", "unconscious", "hospital", "ambulance",
			"smrt", "poginu", "bez svijesti", "bolnic", "hitna");

	static final List<String> HIGH_WORDS = List.of("injur", "bleed", "fracture", "broken", "cut his", "cut her",
			"ozlij", "krvar", "prijelom", "slomi");

	static final List<String> NO_INJURY_WORDS = List.of("no injur", "nobody hurt", "nobody was hurt", "no one hurt",
			"not hurt", "is fine", "nitko nije", "bez ozljeda", "nije ozlijed", "dobro je");

	static final List<String> ACTION_WORDS = List.of("closed", "stopped", "evacuat", "first aid", "cleaned",
			"removed", "secured", "called", "zatvor", "zaustav", "evakuir", "prva pomoc", "ocisc", "uklonj",
			"osigura", "pozva");

	// Same method signature as the real Anthropic adapter: the service cannot tell them apart.
	@Override
	public IncidentDraftProposal extract(String shiftNote, List<CrewSummary> crewsOnSite, Locale locale) {
		// Lower case, accents removed, so 'Požar' matches 'pozar'.
		String text = normalize(shiftNote);
		boolean croatian = locale != null && "hr".equals(locale.getLanguage());

		ProposedCategory category = CATEGORY_KEYWORDS.entrySet().stream()
			.filter(entry -> containsAny(text, entry.getValue()))
			.map(Map.Entry::getKey)
			.findFirst()
			.orElse(ProposedCategory.NONE);
		Severity severity = severity(text, category);
		// Crews are recognised by their name appearing in the note.
		List<Long> crewIds = crewsOnSite.stream()
			.filter(crew -> text.contains(normalize(crew.name())))
			.map(CrewSummary::id)
			.toList();
		String rationale = croatian
				? "Pravila ključnih riječi (stub): kategorija " + category + ", ozbiljnost " + severity + "."
				: "Keyword rules (stub): category " + category + ", severity " + severity + ".";
		// Stub output: a new proposal field must be filled here too, or the tests break.
		return new IncidentDraftProposal(severity, category, crewIds, immediateAction(shiftNote, croatian), rationale);
	}

	// Severity order: CRITICAL words, then HIGH (unless 'no injury'), then LOW, otherwise MEDIUM.
	private static Severity severity(String text, ProposedCategory category) {
		boolean noInjury = containsAny(text, NO_INJURY_WORDS);
		if (containsAny(text, CRITICAL_WORDS)) {
			return Severity.CRITICAL;
		}
		if (!noInjury && containsAny(text, HIGH_WORDS)) {
			return Severity.HIGH;
		}
		if (category == ProposedCategory.NEAR_MISS || category == ProposedCategory.NONE || noInjury) {
			return Severity.LOW;
		}
		return Severity.MEDIUM;
	}

	// Immediate action: the first sentence that describes an action, otherwise a default recommendation.
	/** The first sentence of the note that reports an action, as written; else a recommendation. */
	private static String immediateAction(String note, boolean croatian) {
		for (String sentence : note.split("(?<=[.!?])\\s+")) {
			if (containsAny(normalize(sentence), ACTION_WORDS)) {
				return sentence.strip();
			}
		}
		return croatian ? "Preporuka: zaustaviti rad na tom mjestu i obavijestiti voditelja zaštite na radu."
				: "Recommended: stop work in the area and inform the safety supervisor.";
	}

	private static boolean containsAny(String text, List<String> words) {
		return words.stream().anyMatch(text::contains);
	}

	/** Lower case without diacritics: "Požar na skeli" -> "pozar na skeli". Also maps đ to dj. */
	static String normalize(String text) {
		String lower = text.toLowerCase(Locale.ROOT).replace("đ", "dj");
		return Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
	}

}
