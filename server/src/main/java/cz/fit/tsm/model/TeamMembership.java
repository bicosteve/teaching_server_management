package cz.fit.tsm.model;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

@Entity
@Table(name = "team_members")
@IdClass(TeamMembership.TeamMembershipId.class)
public class TeamMembership {

    @Id
    @Column(name = "team_id", nullable = false)
    private UUID teamId;

    @Id
    @Column(name = "student_id", nullable = false)
    private UUID studentId;

    @Column(name = "project_id")
    private UUID projectId;

    protected TeamMembership() {
    }

    public TeamMembership(UUID teamId, UUID studentId, UUID projectId) {
        this.teamId = teamId;
        this.studentId = studentId;
        this.projectId = projectId;
    }

    public UUID getTeamId() {
        return teamId;
    }

    public UUID getStudentId() {
        return studentId;
    }

    public UUID getProjectId() {
        return projectId;
    }

    public static class TeamMembershipId implements Serializable {

        private UUID teamId;

        private UUID studentId;

        public TeamMembershipId() {
        }

        public TeamMembershipId(UUID teamId, UUID studentId) {
            this.teamId = teamId;
            this.studentId = studentId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof TeamMembershipId)) {
                return false;
            }
            TeamMembershipId that = (TeamMembershipId) o;
            return Objects.equals(teamId, that.teamId) && Objects.equals(studentId, that.studentId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(teamId, studentId);
        }
    }
}
