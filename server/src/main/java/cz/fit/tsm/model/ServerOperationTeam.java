package cz.fit.tsm.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Links a server operation to the single team it acts on (F9 firewall writes),
 * so feedback can resolve the right {@code firewall_rules} row. Structural twin
 * of {@link ServerOperationProject}.
 */
@Entity
@Table(name = "server_operation_teams")
public class ServerOperationTeam {

	@Id
	@Column(name = "operation_id", nullable = false)
	private UUID operationId;

	@Column(name = "team_id", nullable = false)
	private UUID teamId;

	protected ServerOperationTeam() {
	}

	public ServerOperationTeam(UUID operationId, UUID teamId) {
		this.operationId = operationId;
		this.teamId = teamId;
	}

	public UUID getOperationId() {
		return operationId;
	}

	public UUID getTeamId() {
		return teamId;
	}
}
