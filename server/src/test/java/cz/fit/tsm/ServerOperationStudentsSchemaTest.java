package cz.fit.tsm;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * F18 Task 5: pins the {@code server_operation_students} link table in the
 * authoritative {@code init-db.sql} (schema is the migration; {@code ddl-auto=none}).
 *
 * <p>A {@code RECOVER_SSH_LOCKOUT} operation targets a student by login, not a
 * course. To find a student's prior recovery operations for the idempotency and
 * 24h cooldown checks without parsing the JSON {@code payload}, the operation is
 * linked to the student id through this table (mirroring {@code
 * server_operation_courses}). Indexed on {@code student_id} so the lookup is cheap.
 */
class ServerOperationStudentsSchemaTest {

    @Test
    void serverOperationStudentsLinkTableExists() throws Exception {
        String sql = Files.readString(Path.of("scripts/init-db.sql"));
        String block = tableBlock(sql, "server_operation_students");

        assertTrue(block.contains(
                "operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE"),
                "operation_id must be the PK and FK to server_operations");
        assertTrue(block.contains("student_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE"),
                "student_id must be a NOT NULL FK to users");
    }

    @Test
    void serverOperationStudentsIndexedOnStudentId() throws Exception {
        String sql = Files.readString(Path.of("scripts/init-db.sql"));
        assertTrue(sql.contains(
                "idx_server_operation_students_student_id ON server_operation_students (student_id)"),
                "student lookups for idempotency/cooldown must be indexed on student_id");
    }

    private static String tableBlock(String sql, String table) {
        int start = sql.indexOf("CREATE TABLE IF NOT EXISTS " + table + " (");
        assertTrue(start >= 0, table + " table must exist");
        int end = sql.indexOf(");", start);
        assertTrue(end >= 0, table + " table must be terminated");
        return sql.substring(start, end);
    }
}
