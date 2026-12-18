package cz.fit.tsm.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "projects")
public class Project {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "course_id", nullable = false)
    private UUID courseId;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "type", nullable = false)
    private String type;

    @Column(name = "deadline", nullable = false)
    private Instant deadline;

    @Column(name = "status", insertable = false, updatable = false)
    private String status;

    protected Project() {
    }

    public Project(UUID courseId, String name, String type, Instant deadline) {
        this.courseId = courseId;
        this.name = name;
        this.type = type;
        this.deadline = deadline;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCourseId() {
        return courseId;
    }

    public String getName() {
        return name;
    }

    public String getType() {
        return type;
    }

    public Instant getDeadline() {
        return deadline;
    }

    public String getStatus() {
        return status;
    }
}
