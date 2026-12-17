package cz.fit.tsm.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class TeamMembershipTest {

    @Test
    void teamMembership_carriesTeamStudentAndProject() {
        UUID team = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        TeamMembership m = new TeamMembership(team, student, project);
        assertEquals(team, m.getTeamId());
        assertEquals(student, m.getStudentId());
        assertEquals(project, m.getProjectId());
    }
}
