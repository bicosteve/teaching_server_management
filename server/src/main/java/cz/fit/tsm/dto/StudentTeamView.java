package cz.fit.tsm.dto;

import java.util.List;
import java.util.UUID;

/**
 * A student's team as presented to them, unified across the two states a team can
 * be in under the "no new table" model (PR #18): a PENDING {@code IMPORT_TEAMS}
 * operation awaiting admin approval, or a provisioned {@code teams}/{@code
 * team_members} pair created by the approval pipeline.
 *
 * <p>{@code teamName} is the team label (the owner's username for a
 * student-registered team); {@code ownerId} is the student who requested the
 * team, if known (null for a provisioned team with no surviving request link).
 */
public record StudentTeamView(UUID projectId, String teamName, UUID ownerId,
		List<MemberView> members, Status status) {

	public enum Status {
		PENDING, PROVISIONED
	}

	public record MemberView(UUID studentId, String username, String fullName) {
	}
}
