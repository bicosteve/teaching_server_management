package cz.fit.tsm.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserTest {

	@Test
	void updateProfile_updatesEmailAndSinceWhen() {
		User user = new User("First", "Last", "old@x.edu", "hash", UserRole.STUDENT, "olduser", UserStatus.ACTIVE);
		user.updateProfile("A", "B", "ab", "new@x.edu", "2024");
		assertEquals("A", user.getFirstName());
		assertEquals("B", user.getLastName());
		assertEquals("ab", user.getUsername());
		assertEquals("new@x.edu", user.getEmail());
		assertEquals("2024", user.getSinceWhen());
	}

	@Test
	void newConstructor_persistsAdmissionNumberAndSinceWhen() {
		User user = new User("First", "Last", "old@x.edu", "hash", UserRole.STUDENT, "olduser", UserStatus.ACTIVE, "A123", "2024");
		assertEquals("A123", user.getAdmissionNumber());
		assertEquals("2024", user.getSinceWhen());
	}
}
