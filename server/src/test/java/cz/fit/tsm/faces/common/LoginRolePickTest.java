package cz.fit.tsm.faces.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.model.UserRole;

/**
 * Item 5: the login role picker offers Admin / Teacher / Student. A pick is
 * valid only when it matches the account's real role. Teaching assistants (TA)
 * live in the teacher area, so a TA account satisfies the TEACHER pick.
 */
class LoginRolePickTest {

	@Test
	void adminPick_matchesOnlyAdmin() {
		assertTrue(LoginRolePick.ADMIN.matches(UserRole.ADMIN));
		assertFalse(LoginRolePick.ADMIN.matches(UserRole.TEACHER));
		assertFalse(LoginRolePick.ADMIN.matches(UserRole.STUDENT));
		assertFalse(LoginRolePick.ADMIN.matches(UserRole.TA));
	}

	@Test
	void teacherPick_matchesTeacherAndTa() {
		assertTrue(LoginRolePick.TEACHER.matches(UserRole.TEACHER));
		assertTrue(LoginRolePick.TEACHER.matches(UserRole.TA));
		assertFalse(LoginRolePick.TEACHER.matches(UserRole.ADMIN));
		assertFalse(LoginRolePick.TEACHER.matches(UserRole.STUDENT));
	}

	@Test
	void studentPick_matchesOnlyStudent() {
		assertTrue(LoginRolePick.STUDENT.matches(UserRole.STUDENT));
		assertFalse(LoginRolePick.STUDENT.matches(UserRole.ADMIN));
		assertFalse(LoginRolePick.STUDENT.matches(UserRole.TEACHER));
		assertFalse(LoginRolePick.STUDENT.matches(UserRole.TA));
	}
}
