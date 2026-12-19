package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.FirewallRules;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationTeam;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationTeamRepository;
import cz.fit.tsm.repository.TeamRepository;

class FirewallRuleServiceTest {

	private final FirewallRuleValidator validator = new FirewallRuleValidator();
	private final TeamRepository teamRepository = mock(TeamRepository.class);
	private final ProjectRepository projectRepository = mock(ProjectRepository.class);
	private final CourseRepository courseRepository = mock(CourseRepository.class);
	private final FirewallRulesRepository firewallRulesRepository = mock(FirewallRulesRepository.class);
	private final ServerOperationRepository operationRepository = mock(ServerOperationRepository.class);
	private final ServerOperationTeamRepository operationTeamRepository = mock(ServerOperationTeamRepository.class);

	private final FirewallRuleService service = new FirewallRuleService(validator, teamRepository,
			projectRepository, courseRepository, firewallRulesRepository, operationRepository,
			operationTeamRepository,
				Mockito.mock(CourseMutationGuard.class));

	private UUID wireOwnedTeam(UUID teacherId) {
		UUID teamId = UUID.randomUUID();
		UUID projectId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		Team team = new Team(projectId, "Team A", "/path");
		Project project = mock(Project.class);
		when(project.getCourseId()).thenReturn(courseId);
		when(project.getName()).thenReturn("Proj");
		Course course = mock(Course.class);
		when(course.getName()).thenReturn("PA1");
		when(course.getAcademicYear()).thenReturn("2026/2027");
		when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));
		when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
		when(courseRepository.findByIdAndTeacherId(courseId, teacherId)).thenReturn(Optional.of(course));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		return teamId;
	}

	@Test
	void submit_validInput_upsertsAndEnqueuesLinkedOp() {
		UUID teacherId = UUID.randomUUID();
		UUID teamId = wireOwnedTeam(teacherId);
		when(firewallRulesRepository.findByTeamId(teamId)).thenReturn(Optional.empty());

		service.submit(teamId, teacherId, "-A INPUT -j DROP", "sshd : ALL");

		verify(firewallRulesRepository).save(any(FirewallRules.class));
		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository).save(opCaptor.capture());
		ServerOperation op = opCaptor.getValue();
		assertThat(op.getType()).isEqualTo(ServerOperationType.WRITE_FIREWALL_RULES);
		assertThat(op.getPayload()).containsEntry("team_id", teamId.toString());
		assertThat(op.getPayload()).containsEntry("iptables_rules", "-A INPUT -j DROP");
		assertThat(op.getPayload()).containsEntry("hosts_allow", "sshd : ALL");
		ArgumentCaptor<ServerOperationTeam> linkCaptor = ArgumentCaptor.forClass(ServerOperationTeam.class);
		verify(operationTeamRepository).save(linkCaptor.capture());
		assertThat(linkCaptor.getValue().getTeamId()).isEqualTo(teamId);
	}

	@Test
	void submit_invalidIptables_throws400_noStoreNoEnqueue() {
		UUID teacherId = UUID.randomUUID();
		UUID teamId = wireOwnedTeam(teacherId);

		assertThatThrownBy(() -> service.submit(teamId, teacherId, "not a rule", "sshd : ALL"))
				.isInstanceOf(ResponseStatusException.class);

		verify(firewallRulesRepository, never()).save(any());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void submit_resubmit_replacesRow() {
		UUID teacherId = UUID.randomUUID();
		UUID teamId = wireOwnedTeam(teacherId);
		FirewallRules existing = new FirewallRules(teamId, "old", "old");
		when(firewallRulesRepository.findByTeamId(teamId)).thenReturn(Optional.of(existing));

		service.submit(teamId, teacherId, "-A INPUT -j DROP", "sshd : ALL");

		ArgumentCaptor<FirewallRules> captor = ArgumentCaptor.forClass(FirewallRules.class);
		verify(firewallRulesRepository).save(captor.capture());
		assertThat(captor.getValue()).isSameAs(existing);
		assertThat(captor.getValue().getIptablesRules()).isEqualTo("-A INPUT -j DROP");
	}

	@Test
	void submit_notOwned_throws404() {
		UUID teacherId = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();
		UUID projectId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		Team team = new Team(projectId, "Team A", "/path");
		Project project = mock(Project.class);
		when(project.getCourseId()).thenReturn(courseId);
		when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));
		when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
		when(courseRepository.findByIdAndTeacherId(courseId, teacherId)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.submit(teamId, teacherId, "-A INPUT -j DROP", ""))
				.isInstanceOf(ResponseStatusException.class);
		verify(firewallRulesRepository, never()).save(any());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void submit_injectionText_throws400() {
		UUID teacherId = UUID.randomUUID();
		UUID teamId = wireOwnedTeam(teacherId);

		assertThatThrownBy(() -> service.submit(teamId, teacherId, "-A INPUT `whoami`", ""))
				.isInstanceOf(ResponseStatusException.class);
		verify(firewallRulesRepository, never()).save(any());
	}
}
