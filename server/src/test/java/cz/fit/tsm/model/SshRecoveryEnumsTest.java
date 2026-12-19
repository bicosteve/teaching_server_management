package cz.fit.tsm.model;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * F18 Task 1: the new {@link ServerOperationType#RECOVER_SSH_LOCKOUT} operation
 * type and the new {@link UserRole#AGENT} service-account role exist, and the
 * existing operation types are preserved (exactly one new type added).
 */
class SshRecoveryEnumsTest {

    @Test
    void recoverSshLockoutOperationTypeExists() {
        assertDoesNotThrow(() -> ServerOperationType.valueOf("RECOVER_SSH_LOCKOUT"));
    }

    @Test
    void agentRoleExists() {
        assertDoesNotThrow(() -> UserRole.valueOf("AGENT"));
    }

    @Test
    void exactlyOneNewOperationTypeAddedAndPriorTypesPreserved() {
        var types = Arrays.stream(ServerOperationType.values()).map(Enum::name).toList();
        // The 11 operation types that existed before F18 must all still be present.
        for (String prior : new String[] {
                "CREATE_COURSE", "UPDATE_COURSE", "DELETE_COURSE",
                "IMPORT_STUDENTS", "IMPORT_TEAMS", "DELETE_STUDENTS",
                "PROVISION_FOLDERS", "SCAN_SUBMISSIONS", "WRITE_FIREWALL_RULES",
                "ARCHIVE_COURSE", "UNARCHIVE_COURSE" }) {
            assertTrue(types.contains(prior), "missing prior op type: " + prior);
        }
        assertEquals(12, types.size(), "expected exactly one new op type (RECOVER_SSH_LOCKOUT)");
    }
}
