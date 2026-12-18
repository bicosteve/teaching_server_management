package cz.fit.tsm.model;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.security.UserPrincipal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class UserStatusTest {

    @Test
    void markedForRemoval_enumValueExists() {
        assertEquals(UserStatus.MARKED_FOR_REMOVAL, UserStatus.valueOf("MARKED_FOR_REMOVAL"));
    }

    @Test
    void deleteStudents_enumValueExists() {
        assertEquals(ServerOperationType.DELETE_STUDENTS, ServerOperationType.valueOf("DELETE_STUDENTS"));
    }

    @Test
    void markedForRemoval_userCannotLogIn() {
        User user = new User("First", "Last", "test@x.edu", "hash", UserRole.STUDENT, "testuser", UserStatus.MARKED_FOR_REMOVAL);
        UserPrincipal principal = new UserPrincipal(user);
        assertFalse(principal.isEnabled());
    }
}
