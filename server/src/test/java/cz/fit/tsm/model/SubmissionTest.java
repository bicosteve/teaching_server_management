package cz.fit.tsm.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SubmissionTest {

	private static final UUID A_ID = UUID.randomUUID();
	private static final UUID STU_ID = UUID.randomUUID();
	private static final UUID P_ID = UUID.randomUUID();
	private static final UUID T_ID = UUID.randomUUID();
	private static final Instant NOW = Instant.parse("2026-12-31T23:59:00Z");

	@Test
	void forAssignment_setsIndividualTrackOnly() {
		Submission s = Submission.forAssignment(A_ID, STU_ID, "/p", NOW);

		assertEquals(A_ID, s.getAssignmentId());
		assertEquals(STU_ID, s.getStudentId());
		assertEquals("/p", s.getStoragePath());
		assertEquals(NOW, s.getSubmittedAt());
		assertNull(s.getProjectId());
		assertNull(s.getTeamId());
	}

	@Test
	void forTeam_setsTeamTrackOnly() {
		Submission s = Submission.forTeam(P_ID, T_ID, "/p", NOW);

		assertEquals(P_ID, s.getProjectId());
		assertEquals(T_ID, s.getTeamId());
		assertEquals("/p", s.getStoragePath());
		assertEquals(NOW, s.getSubmittedAt());
		assertNull(s.getAssignmentId());
		assertNull(s.getStudentId());
	}
}
