package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.EnrollmentRepository;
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

	public StudentTeamService(UserRepository userRepository, EnrollmentRepository enrollmentRepository,
			StudentTeamQuery studentTeamQuery, StudentTeamPayloadFactory payloadFactory,
			ServerOperationRepository serverOperationRepository,
			ServerOperationProjectRepository serverOperationProjectRepository) {
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.studentTeamQuery = studentTeamQuery;
		this.payloadFactory = payloadFactory;
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationProjectRepository = serverOperationProjectRepository;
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
		// Task 4: deadline-collision check goes here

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

	private static ResponseStatusException reject(String messageKey) {
		return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, messageKey);
	}
}
