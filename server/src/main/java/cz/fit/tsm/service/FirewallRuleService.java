package cz.fit.tsm.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.FirewallRules;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationTeam;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationTeamRepository;
import cz.fit.tsm.repository.TeamRepository;

/**
 * Firewall-rule submission (F9/F10). {@link #submit} validates the two rule
 * texts (F10), upserts the team's {@code firewall_rules} row (source of truth),
 * and enqueues a {@code WRITE_FIREWALL_RULES} operation whose stored payload
 * carries the team path context + validated rule texts; the client writes the
 * two files over the approve → apply → report spine. Ownership (teacher owns
 * the team's project's course) is checked on the trigger (404 otherwise).
 */
@Service
public class FirewallRuleService {

	private static final Logger log = LoggerFactory.getLogger(FirewallRuleService.class);

	private final FirewallRuleValidator validator;
	private final TeamRepository teamRepository;
	private final ProjectRepository projectRepository;
	private final CourseRepository courseRepository;
	private final FirewallRulesRepository firewallRulesRepository;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationTeamRepository operationTeamRepository;
	private final CourseMutationGuard mutationGuard;

	public FirewallRuleService(FirewallRuleValidator validator, TeamRepository teamRepository,
			ProjectRepository projectRepository, CourseRepository courseRepository,
			FirewallRulesRepository firewallRulesRepository, ServerOperationRepository operationRepository,
			ServerOperationTeamRepository operationTeamRepository,
			CourseMutationGuard mutationGuard) {
		this.validator = validator;
		this.teamRepository = teamRepository;
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
		this.firewallRulesRepository = firewallRulesRepository;
		this.operationRepository = operationRepository;
		this.operationTeamRepository = operationTeamRepository;
		this.mutationGuard = mutationGuard;
	}

	@Transactional
	public UUID submit(UUID teamId, UUID teacherId, String iptablesRules, String hostsAllow) {
		Team team = teamRepository.findById(teamId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Team not found"));
		Project project = projectRepository.findById(team.getProjectId())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
		Course course = courseRepository.findByIdAndTeacherId(project.getCourseId(), teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// F12 read-only guard: reject firewall-rule writes on an archived / mid-archive course.
		mutationGuard.assertCourseMutable(course);

		FirewallRuleValidator.ValidationResult iptablesResult = validator.validateIptables(iptablesRules);
		if (!iptablesResult.valid()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, iptablesResult.errorKey());
		}
		FirewallRuleValidator.ValidationResult hostsResult = validator.validateHostsAllow(hostsAllow);
		if (!hostsResult.valid()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, hostsResult.errorKey());
		}

		String iptables = iptablesRules != null ? iptablesRules : "";
		String hosts = hostsAllow != null ? hostsAllow : "";

		FirewallRules row = firewallRulesRepository.findByTeamId(teamId)
				.map(existing -> {
					existing.setRules(iptables, hosts);
					return existing;
				})
				.orElseGet(() -> new FirewallRules(teamId, iptables, hosts));
		firewallRulesRepository.save(row);

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("team_id", teamId.toString());
		payload.put("course_name", course.getName());
		payload.put("academic_year", course.getAcademicYear());
		payload.put("project_name", project.getName());
		payload.put("team_name", team.getName());
		payload.put("iptables_rules", iptables);
		payload.put("hosts_allow", hosts);

		ServerOperation operation = new ServerOperation(
				ServerOperationType.WRITE_FIREWALL_RULES,
				payload,
				ServerOperationStatus.PENDING,
				teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationTeamRepository.save(new ServerOperationTeam(saved.getId(), teamId));

		log.info("submit: enqueued WRITE_FIREWALL_RULES op={} team={} teacher={}",
				saved.getId(), teamId, teacherId);
		return saved.getId();
	}
}
