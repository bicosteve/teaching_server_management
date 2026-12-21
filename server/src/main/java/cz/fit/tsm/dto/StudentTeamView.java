package cz.fit.tsm.dto;

import java.util.List;
import java.util.UUID;

/**
 * A student's team as presented to them, unified across the states a team can
 * be in under the "no new table" model (PR #18): a PENDING or APPROVED {@code IMPORT_TEAMS}
 * operation awaiting approval or execution, or a provisioned {@code teams}/{@code
 * team_members} pair created by the approval pipeline.
 *
 * <p>{@code teamName} is the team label (the owner's username for a
 * student-registered team); {@code ownerId} is the student who owns the team —
 * for an in-flight team the op's {@code requestedBy}, and for a PROVISIONED team
 * recovered from the team name (which equals the owner's username). It is null
 * only when the owning user can no longer be resolved.
 */
public record StudentTeamView(UUID projectId, String teamName, UUID ownerId,
		List<MemberView> members, Status status) {

	public enum Status {
		PENDING, APPROVED, PROVISIONED
	}

	public record MemberView(UUID studentId, String username, String fullName) {
	}
}
