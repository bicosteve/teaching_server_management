package cz.fit.tsm.faces.admin;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;

import cz.fit.tsm.model.AuditLog;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.AuditLogRepository;
import cz.fit.tsm.repository.UserRepository;
import jakarta.faces.context.FacesContext;
import jakarta.inject.Named;

/**
 * Read-only admin viewer for the F15 audit log. Lists the 100 most recent
 * generated/confirmed entries, newest first, with the actor resolved to a
 * display name. No mutation — the audit trail is append-only and the admin
 * URL space is already role-gated.
 */
@Named
@Component
@SessionScope
public class AdminAuditBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private final AuditLogRepository auditLogRepository;
	private final UserRepository userRepository;
	private List<AuditLogRow> entries;

	public AdminAuditBean(AuditLogRepository auditLogRepository, UserRepository userRepository) {
		this.auditLogRepository = auditLogRepository;
		this.userRepository = userRepository;
	}

	public List<AuditLogRow> getEntries() {
		if (entries == null) {
			reload();
		}
		return entries;
	}

	/** Refresh cache on full page loads; keep it for AJAX postbacks. */
	public void onPageLoad() {
		FacesContext faces = FacesContext.getCurrentInstance();
		if (!faces.getPartialViewContext().isAjaxRequest()) {
			reload();
		}
	}

	private void reload() {
		entries = auditLogRepository.findTop100ByOrderByCreatedAtDesc().stream()
				.map(this::toRow)
				.toList();
	}

	private AuditLogRow toRow(AuditLog log) {
		return new AuditLogRow(resolveActor(log.getUserId()), log.getAction(), log.getCreatedAt());
	}

	private String resolveActor(UUID userId) {
		return userRepository.findById(userId)
				.map(this::displayName)
				.orElse(userId.toString());
	}

	private String displayName(User user) {
		String first = user.getFirstName() == null ? "" : user.getFirstName();
		String last = user.getLastName() == null ? "" : user.getLastName();
		String full = (first + " " + last).trim();
		return full.isEmpty() ? user.getUsername() : full;
	}

	/** A single audit row shaped for the viewer. */
	public record AuditLogRow(String actor, String action, Instant when) {

		/** The timestamp as "dd MMM yyyy, HH:mm" in the app's local zone. */
		public String whenDisplay() {
			return cz.fit.tsm.faces.common.DateTimeDisplay.format(when);
		}
	}
}
