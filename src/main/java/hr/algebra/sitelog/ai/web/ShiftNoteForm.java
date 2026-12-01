package hr.algebra.sitelog.ai.web;

import jakarta.validation.constraints.NotNull;

/**
 * The shift note form ("Analyse note"). Only the site is checked here; the note itself (blank,
 * too long) is checked by {@code IncidentDraftService}, so the screen and the REST API refuse
 * the same notes with the same message ({@code validation.aiDraft.shiftNote.*}).
 */
public class ShiftNoteForm {

	@NotNull(message = "{validation.aiDraft.site.required}")
	private Long siteId;

	private String shiftNote;

	public Long getSiteId() {
		return siteId;
	}

	public void setSiteId(Long siteId) {
		this.siteId = siteId;
	}

	public String getShiftNote() {
		return shiftNote;
	}

	public void setShiftNote(String shiftNote) {
		this.shiftNote = shiftNote;
	}

}
