package cz.fit.tsm.faces.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.model.AuditLog;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.AuditLogRepository;
import cz.fit.tsm.repository.UserRepository;

class AdminAuditBeanTest {

	@Test
	void getEntries_mapsNewestFirstWithActorName() {
		UUID adaId = UUID.randomUUID();
		UUID ghostId = UUID.randomUUID();

		AuditLog newer = new AuditLog(adaId, "CONFIRMED CREATE_COURSE (op 11111111)");
		AuditLog older = new AuditLog(ghostId, "GENERATED IMPORT_STUDENTS (op 22222222)");

		AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);
		UserRepository userRepository = mock(UserRepository.class);
		// repo already returns newest-first
		when(auditLogRepository.findTop100ByOrderByCreatedAtDesc())
				.thenReturn(List.of(newer, older));
		when(userRepository.findById(eq(adaId)))
				.thenReturn(Optional.of(new User("Ada", "Lovelace", "ada@x.com", "h",
						UserRole.ADMIN, "ada", UserStatus.ACTIVE)));
		when(userRepository.findById(eq(ghostId))).thenReturn(Optional.empty());

		AdminAuditBean bean = new AdminAuditBean(auditLogRepository, userRepository);
		List<AdminAuditBean.AuditLogRow> rows = bean.getEntries();

		assertThat(rows).hasSize(2);
		// newest first, actor resolved to display name
		assertThat(rows.get(0).actor()).isEqualTo("Ada Lovelace");
		assertThat(rows.get(0).action()).isEqualTo("CONFIRMED CREATE_COURSE (op 11111111)");
		assertThat(rows.get(0).when()).isInstanceOf(Instant.class);
		// unknown user falls back to the raw id string
		assertThat(rows.get(1).actor()).isEqualTo(ghostId.toString());
		assertThat(rows.get(1).action()).isEqualTo("GENERATED IMPORT_STUDENTS (op 22222222)");
	}

	@Test
	void getEntries_blankName_fallsBackToUsername() {
		UUID id = UUID.randomUUID();
		AuditLog row = new AuditLog(id, "CONFIRMED CREATE_COURSE (op 33333333)");

		AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);
		UserRepository userRepository = mock(UserRepository.class);
		when(auditLogRepository.findTop100ByOrderByCreatedAtDesc()).thenReturn(List.of(row));
		// first/last are empty strings (non-null) -> must fall back to username, not blank
		when(userRepository.findById(eq(id)))
				.thenReturn(Optional.of(new User("", "", "svc@x.com", "h",
						UserRole.ADMIN, "svcacct", UserStatus.ACTIVE)));

		AdminAuditBean bean = new AdminAuditBean(auditLogRepository, userRepository);

		assertThat(bean.getEntries().get(0).actor()).isEqualTo("svcacct");
	}
}
