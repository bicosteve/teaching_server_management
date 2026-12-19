package cz.fit.tsm.security;

import cz.fit.tsm.model.UserRole;

public final class RoleHomes {

	private RoleHomes() {
	}

	public static String path(UserRole role) {
		return switch (role) {
			case ADMIN -> "/admin/index";
			case TEACHER -> "/teacher/index";
			case STUDENT -> "/student/index";
			case TA -> "/teacher/index";
			// AGENT is an API-only service account (F18 SSH-recovery cron): it
			// never browses the web UI, so it has no home page — send it to login.
			case AGENT -> "/login";
		};
	}

	public static String facesRedirect(UserRole role) {
		return path(role) + ".xhtml?faces-redirect=true";
	}
}
