package cz.fit.tsm.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.User;

public interface UserRepository extends JpaRepository<User, UUID> {

	Optional<User> findByUsername(String username);

	/**
	 * Case-insensitive username lookup. Used by the student import's login-conflict
	 * check so an imported (always-lowercase) login never silently collides with a
	 * mixed-case username created by another path on a case-insensitive consumer.
	 */
	Optional<User> findByUsernameIgnoreCase(String username);

	Optional<User> findByEmail(String email);

	Optional<User> findByUsernameOrEmail(String username, String email);

	/**
	 * Admission-number lookup. This is the student import's identity key (C4):
	 * a row matches an existing student by {@code admission_number}, not email.
	 */
	Optional<User> findByAdmissionNumber(String admissionNumber);
}
