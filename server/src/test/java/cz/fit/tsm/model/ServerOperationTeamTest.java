package cz.fit.tsm.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class ServerOperationTeamTest {

	@Test
	void constructor_exposesIds() {
		UUID opId = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();

		ServerOperationTeam link = new ServerOperationTeam(opId, teamId);

		assertThat(link.getOperationId()).isEqualTo(opId);
		assertThat(link.getTeamId()).isEqualTo(teamId);
	}
}
