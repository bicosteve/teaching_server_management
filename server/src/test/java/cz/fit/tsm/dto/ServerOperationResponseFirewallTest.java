package cz.fit.tsm.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;

class ServerOperationResponseFirewallTest {

	@Test
	void from_passesThroughFirewallPayloadUnchanged() {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("team_id", UUID.randomUUID().toString());
		payload.put("iptables_rules", "-A INPUT -j DROP");
		payload.put("hosts_allow", "sshd : ALL");
		ServerOperation op = new ServerOperation(
				ServerOperationType.WRITE_FIREWALL_RULES, payload,
				ServerOperationStatus.PENDING, UUID.randomUUID());

		ServerOperationResponse response = ServerOperationResponse.from(
				op, "teacher", null, null, null, null, null, null, null, null, null);

		assertThat(response.payload()).containsEntry("iptables_rules", "-A INPUT -j DROP");
		assertThat(response.payload()).containsEntry("hosts_allow", "sshd : ALL");
		assertThat(response.payload()).containsKey("team_id");
		// No decorating sub-block is added for firewall ops.
		assertThat(response.payload()).doesNotContainKey("provisioning");
		assertThat(response.payload()).doesNotContainKey("scan");
	}
}
