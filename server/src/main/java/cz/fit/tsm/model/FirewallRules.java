package cz.fit.tsm.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A team's submitted firewall configuration (F9/F10): the {@code iptables} and
 * {@code hosts.allow} rule texts, keyed one-per-team. The DB row is the source
 * of truth; the two on-disk files are a projection the client writes over the
 * operation spine. {@code lastWriteStatus} reflects the most recent write op's
 * feedback ({@code PENDING}/{@code WRITTEN}/{@code FAILED}).
 */
@Entity
@Table(name = "firewall_rules")
public class FirewallRules {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "team_id", nullable = false, unique = true)
	private UUID teamId;

	@Column(name = "iptables_rules", columnDefinition = "TEXT")
	private String iptablesRules;

	@Column(name = "hosts_allow", columnDefinition = "TEXT")
	private String hostsAllow;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "last_write_status", nullable = false)
	private String lastWriteStatus;

	protected FirewallRules() {
	}

	public FirewallRules(UUID teamId, String iptablesRules, String hostsAllow) {
		this.teamId = teamId;
		this.iptablesRules = iptablesRules;
		this.hostsAllow = hostsAllow;
		this.updatedAt = Instant.now();
		this.lastWriteStatus = "PENDING";
	}

	/** Replaces both rule texts and resets the write status to PENDING. */
	public void setRules(String iptablesRules, String hostsAllow) {
		this.iptablesRules = iptablesRules;
		this.hostsAllow = hostsAllow;
		this.updatedAt = Instant.now();
		this.lastWriteStatus = "PENDING";
	}

	public UUID getId() {
		return id;
	}

	public UUID getTeamId() {
		return teamId;
	}

	public String getIptablesRules() {
		return iptablesRules;
	}

	public String getHostsAllow() {
		return hostsAllow;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public String getLastWriteStatus() {
		return lastWriteStatus;
	}

	public void setLastWriteStatus(String lastWriteStatus) {
		this.lastWriteStatus = lastWriteStatus;
	}
}
