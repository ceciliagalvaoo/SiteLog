package hr.algebra.sitelog.incident.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * "Mark as done" modal of a corrective action on the incident detail: what was done (required)
 * and the incident version shown on the page.
 */
public class CorrectiveActionDoneForm {

	@NotBlank(message = "{validation.correctiveAction.completionNote.required}")
	@Size(max = 2000, message = "{validation.size.max}")
	private String completionNote;

	@NotNull(message = "{validation.version.required}")
	private Long version;

	public String getCompletionNote() {
		return completionNote;
	}

	public void setCompletionNote(String completionNote) {
		this.completionNote = completionNote;
	}

	public Long getVersion() {
		return version;
	}

	public void setVersion(Long version) {
		this.version = version;
	}

}
