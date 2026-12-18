package cz.fit.tsm.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class FirewallRulesTest {

	@Test
	void constructor_setsPendingStatusAndTimestamp() {
		UUID teamId = UUID.randomUUID();

		FirewallRules rules = new FirewallRules(teamId, "a", "b");

		assertThat(rules.getTeamId()).isEqualTo(teamId);
		assertThat(rules.getIptablesRules()).isEqualTo("a");
		assertThat(rules.getHostsAllow()).isEqualTo("b");
		assertThat(rules.getLastWriteStatus()).isEqualTo("PENDING");
		assertThat(rules.getUpdatedAt()).isNotNull();
	}

	@Test
	void setRules_replacesTextAndResetsStatus() {
		FirewallRules rules = new FirewallRules(UUID.randomUUID(), "a", "b");
		rules.setLastWriteStatus("WRITTEN");

		rules.setRules("x", "y");

		assertThat(rules.getIptablesRules()).isEqualTo("x");
		assertThat(rules.getHostsAllow()).isEqualTo("y");
		assertThat(rules.getLastWriteStatus()).isEqualTo("PENDING");
	}
}
