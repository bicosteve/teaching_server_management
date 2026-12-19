package cz.fit.tsm.dto;

/**
 * One row in the teacher's F6 send-status window: a student's email and whether their
 * set-password-link email was {@code SENT} or {@code FAILED} (with the reason, for failures).
 * A read-only projection of {@link cz.fit.tsm.model.EmailSendLog} for the view.
 */
public record EmailSendLogView(String email, String status, String error) {
}
