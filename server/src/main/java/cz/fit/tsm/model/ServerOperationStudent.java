package cz.fit.tsm.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Links a {@code RECOVER_SSH_LOCKOUT} operation (F18) to the student it recovers.
 *
 * <p>Such an operation targets a student by login (stored in the JSON payload),
 * not a course, so it has no {@link ServerOperationCourse}. This typed link lets
 * the idempotency and 24h-cooldown checks find a student's prior recovery
 * operations by an indexed {@code student_id} join rather than parsing JSON.
 * Mirrors {@link ServerOperationCourse}.
 */
@Entity
@Table(name = "server_operation_students")
public class ServerOperationStudent {

    @Id
    @Column(name = "operation_id", nullable = false)
    private UUID operationId;

    @Column(name = "student_id", nullable = false)
    private UUID studentId;

    protected ServerOperationStudent() {
    }

    public ServerOperationStudent(UUID operationId, UUID studentId) {
        this.operationId = operationId;
        this.studentId = studentId;
    }

    public UUID getOperationId() {
        return operationId;
    }

    public UUID getStudentId() {
        return studentId;
    }
}
