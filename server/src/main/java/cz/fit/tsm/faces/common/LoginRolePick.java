package cz.fit.tsm.faces.common;

import java.util.Set;

import cz.fit.tsm.model.UserRole;

/**
 * Item 5: the role a user selects on the login page so they land in the right
 * place. The three human-facing areas are Admin, Teacher, and Student.
 *
 * <p>A pick is <em>validated</em> against the account's real role at login:
 * picking a role the account does not have is rejected. Teaching assistants (TA)
 * work in the teacher area, so a TA account satisfies the {@link #TEACHER} pick.
 * The API-only AGENT role never logs in through the web UI and has no pick.
 */
public enum LoginRolePick {

	ADMIN(Set.of(UserRole.ADMIN)),
	TEACHER(Set.of(UserRole.TEACHER, UserRole.TA)),
	STUDENT(Set.of(UserRole.STUDENT));

	private final Set<UserRole> accepts;

	LoginRolePick(Set<UserRole> accepts) {
		this.accepts = accepts;
	}

	/** Whether an account with {@code role} may sign in under this pick. */
	public boolean matches(UserRole role) {
		return accepts.contains(role);
	}
}
