package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import cz.fit.tsm.model.AuditLog;
import cz.fit.tsm.repository.AuditLogRepository;

class AuditServiceTest {

	@Test
	void record_savesRow() {
		AuditLogRepository repo = mock(AuditLogRepository.class);
		AuditService service = new AuditService(repo);
		UUID actor = UUID.randomUUID();

		service.record(actor, "GENERATED CREATE_COURSE (op 1a2b3c4d)");

		ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
		verify(repo).save(captor.capture());
		assertThat(captor.getValue().getUserId()).isEqualTo(actor);
		assertThat(captor.getValue().getAction()).isEqualTo("GENERATED CREATE_COURSE (op 1a2b3c4d)");
	}
}
