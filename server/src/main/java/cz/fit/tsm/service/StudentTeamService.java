package cz.fit.tsm.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.StudentTeamView;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Lets a student register a team (PR #18) by REUSING the existing
 * {@code IMPORT_TEAMS} server operation — there is no student-team table. A
 * registration builds an {@code IMPORT_TEAMS} payload from the student-picked
 * roster (team name = owner's username) and enqueues a PENDING
 * {@link ServerOperation} linked to the project via a
 * {@link ServerOperationProject} row, mirroring {@link TeamImportService#requestImport}.
 * The existing admin-approval pipeline then provisions the real
 * {@code teams}/{@code team_members} and their Linux group.
 *
 * <p>The roster is validated before it is enqueued: at most five distinct
 * members (owner + up to four others, the owner counted exactly once), every
 * member ACTIVE in the course, and no member already on a team (provisioned or
 * pending, per {@link StudentTeamQuery#teamedStudentIds}).
 */
@Service
@Transactional
public class StudentTeamService {

	private static final Logger log = LoggerFactory.getLogger(StudentTeamService.class);

	/** Owner + up to four others. */
	private static final int MAX_TEAM_SIZE = 5;

	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final StudentTeamQuery studentTeamQuery;
	private final StudentTeamPayloadFactory payloadFactory;
	private final ServerOperationRepository serverOperationRepository;
	private final ServerOperationProjectRepository serverOperationProjectRepository;
	private final ProjectRepository projectRepository;

	public StudentTeamService(UserRepository userRepository, EnrollmentRepository enrollmentRepository,
			StudentTeamQuery studentTeamQuery, StudentTeamPayloadFactory payloadFactory,
			ServerOperationRepository serverOperationRepository,
			ServerOperationProjectRepository serverOperationProjectRepository,
			ProjectRepository projectRepository) {
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.studentTeamQuery = studentTeamQuery;
		this.payloadFactory = payloadFactory;
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationProjectRepository = serverOperationProjectRepository;
		this.projectRepository = projectRepository;
	}

	/**
	 * Validates a student-picked roster and enqueues a PENDING
	 * {@code IMPORT_TEAMS} operation linked to the project for admin approval.
	 * Creates no Team/TeamMembership rows. Returns the created operation's id.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} if the owner is
	 *         unknown, the distinct roster exceeds five, a member is not ACTIVE in
	 *         the course, or a member is already on a team.
	 */
	public UUID registerTeam(UUID ownerId, UUID courseId, UUID projectId, List<UUID> memberIds) {
		assertNoDeadlineCollision(ownerId, courseId, projectId);

		User owner = userRepository.findById(ownerId)
				.orElseThrow(() -> reject("studentTeam.ownerNotFound"));

		// Distinct member set: the owner is always included exactly once, and
		// repeated picks collapse. LinkedHashSet keeps a stable owner-first order.
		Set<UUID> distinctMembers = new LinkedHashSet<>();
		distinctMembers.add(ownerId);
		if (memberIds != null) {
			distinctMembers.addAll(memberIds);
		}

		if (distinctMembers.size() > MAX_TEAM_SIZE) {
			throw reject("studentTeam.tooMany");
		}

		Set<UUID> activeStudentIds = enrollmentRepository
				.findByCourseIdAndStatus(courseId, EnrollmentStatus.ACTIVE).stream()
				.map(Enrollment::getStudentId)
				.collect(Collectors.toSet());
		if (!activeStudentIds.contains(ownerId)) {
			throw reject("studentTeam.ownerNotActive");
		}
		for (UUID memberId : distinctMembers) {
			if (!activeStudentIds.contains(memberId)) {
				throw reject("studentTeam.notActive");
			}
		}

		Set<UUID> teamedStudentIds = studentTeamQuery.teamedStudentIds(courseId);
		for (UUID memberId : distinctMembers) {
			if (teamedStudentIds.contains(memberId)) {
				throw reject("studentTeam.alreadyTeamed");
			}
		}

		List<String> admissionNumbers = new ArrayList<>();
		for (UUID memberId : distinctMembers) {
			User member = userRepository.findById(memberId)
					.orElseThrow(() -> reject("studentTeam.memberNotFound"));
			admissionNumbers.add(member.getAdmissionNumber());
		}

		Map<String, Object> payload = payloadFactory.build(owner.getUsername(), admissionNumbers);
		ServerOperation saved = serverOperationRepository.save(new ServerOperation(
				ServerOperationType.IMPORT_TEAMS, payload, ServerOperationStatus.PENDING, ownerId));
		serverOperationProjectRepository.save(new ServerOperationProject(saved.getId(), projectId));
		log.info("registerTeam: enqueued IMPORT_TEAMS op={} project={} owner={} members={}",
				saved.getId(), projectId, ownerId, distinctMembers.size());

		return saved.getId();
	}

	/**
	 * Enforces decision #9: a team may not be attached to two projects in the SAME
	 * course whose {@link Project#getDeadline() deadline} is exactly equal. The check
	 * is scoped strictly to {@code courseId} — the owner's existing team is looked up
	 * only within this course (via {@link StudentTeamQuery#myTeam}), and only projects
	 * belonging to this course are considered.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} with key
	 *     {@code studentTeam.deadlineCollision} if the owner's existing team in the
	 *     course is attached to a different project whose deadline equals the target's.
	 */
	private void assertNoDeadlineCollision(UUID ownerId, UUID courseId, UUID targetProjectId) {
		// No existing team in this course -> nothing to collide with.
		Optional<StudentTeamView> existing = studentTeamQuery.myTeam(ownerId, courseId);
		if (existing.isEmpty()) {
			return;
		}
		UUID existingProjectId = existing.get().projectId();
		// Same project the team is already on -> not a collision.
		if (existingProjectId == null || existingProjectId.equals(targetProjectId)) {
			return;
		}

		Instant targetDeadline = deadlineInCourse(targetProjectId, courseId);
		Instant existingDeadline = deadlineInCourse(existingProjectId, courseId);
		// If either deadline is unresolvable (unknown project, or one in another course), we
		// cannot compare them, so we treat that as "no collision" and allow the attach.
		if (targetDeadline != null && targetDeadline.equals(existingDeadline)) {
			throw reject("studentTeam.deadlineCollision");
		}
	}

	/**
	 * The deadline of the project, but only when it belongs to {@code courseId}
	 * (scoping guard). Returns {@code null} if the project is unknown or in another
	 * course, in which case it cannot participate in a collision.
	 */
	private Instant deadlineInCourse(UUID projectId, UUID courseId) {
		return projectRepository.findById(projectId)
				.filter(project -> courseId.equals(project.getCourseId()))
				.map(Project::getDeadline)
				.orElse(null);
	}

	private static ResponseStatusException reject(String messageKey) {
		return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, messageKey);
	}
}
