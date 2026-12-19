package cz.fit.tsm.dto;

import java.util.List;
import java.util.UUID;

/**
 * A read-only projection of a provisioned student team on a project for the
 * teacher's "Manage Projects" view: the team and the display info of each of its
 * members. Unlike {@link StudentTeamView}, this covers all teams on a project
 * (not a single student's team) and is used purely for display, so it carries no
 * pending/provisioned state.
 */
public record ProjectTeamView(UUID teamId, String teamName, List<Member> members) {

    public record Member(UUID studentId, String username, String fullName) {
    }
}
