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
import cz.fit.tsm.repository.CourseRepository;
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
 * in flight, per {@link StudentTeamQuery#teamedStudentIds}). Requests lock the
 * course row so the check and the enqueue are atomic with respect to other team
 * requests and team-import execution in the same course.
 */
@Service
@Transactional
public class StudentTeamService {

	private static final Logger log = LoggerFactory.getLogger(StudentTeamService.class);

	/** Owner + up to four others. */
	private static final int MAX_TEAM_SIZE = 5;

	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final StudentTeamQuery studentTeamQuery;
	private final StudentTeamPayloadFactory payloadFactory;
	private final ServerOperationRepository serverOperationRepository;
	private final ServerOperationProjectRepository serverOperationProjectRepository;
	private final ProjectRepository projectRepository;
	private final ServerOperationService serverOperationService;

	public StudentTeamService(UserRepository userRepository, EnrollmentRepository enrollmentRepository,
			StudentTeamQuery studentTeamQuery, StudentTeamPayloadFactory payloadFactory,
			ServerOperationRepository serverOperationRepository,
			ServerOperationProjectRepository serverOperationProjectRepository,
			ProjectRepository projectRepository,
			ServerOperationService serverOperationService, CourseRepository courseRepository) {
		this.courseRepository = courseRepository;
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.studentTeamQuery = studentTeamQuery;
		this.payloadFactory = payloadFactory;
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationProjectRepository = serverOperationProjectRepository;
		this.projectRepository = projectRepository;
		this.serverOperationService = serverOperationService;
	}

	/**
	 * Validates a student-picked roster and enqueues a PENDING
	 * {@code IMPORT_TEAMS} operation linked to the project for admin approval.
	 * Creates no Team/TeamMembership rows. Returns the created operation's id.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} if the project is not
	 *         in the course, the owner is unknown, the distinct roster exceeds five, a member is not ACTIVE in
	 *         the course, or a member is already on a team.
	 */
	public UUID registerTeam(UUID ownerId, UUID courseId, UUID projectId, List<UUID> memberIds) {
		// First-time registration excludes nobody from the already-teamed check: the
		// owner must not already be on any team (provisioned or pending).
		return enqueueTeamOp(ownerId, courseId, projectId, memberIds, false);
	}

	/**
	 * Owner-only roster change: enqueue a FRESH {@code IMPORT_TEAMS} op (a named-team replacement
	 * import) with the given roster. Unlike {@link #registerTeam}, reservations held by the
	 * caller's OWN team (the provisioned team named after them and operations they requested)
	 * are ignored, so re-adding current teammates is allowed. Reservations held by any other
	 * team still count: a mere member cannot claim their teammates, and adding someone on
	 * ANOTHER team is refused.
	 * Returns the created operation's id.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} with the same keys as
	 *     {@link #registerTeam} (size, active enrollment, already-teamed, deadline).
	 */
	public UUID editRoster(UUID ownerId, UUID courseId, UUID projectId, List<UUID> memberIds) {
		return enqueueTeamOp(ownerId, courseId, projectId, memberIds, true);
	}

	/**
	 * Attach the owner's team to a (possibly different) project in the course. Runs the
	 * deadline-collision check for {@code newProjectId} and, like {@link #editRoster},
	 * ignores only reservations held by the caller's own team.
	 * Returns the created operation's id.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} with the same keys as
	 *     {@link #registerTeam} (notably {@code studentTeam.deadlineCollision}).
	 */
	public UUID attachToProject(UUID ownerId, UUID courseId, UUID newProjectId, List<UUID> memberIds) {
		return enqueueTeamOp(ownerId, courseId, newProjectId, memberIds, true);
	}

	/**
	 * Shared validate + enqueue path behind {@link #registerTeam}, {@link #editRoster}
	 * and {@link #attachToProject}.
	 *
	 * <p>The course row is locked first, before any team state is read, so that
	 * concurrent requests (and IMPORT_TEAMS execution, which takes the same lock) for
	 * one course run one at a time: the next request sees the previous one's
	 * reservation. Then the project must belong to the course, and the roster is
	 * validated (deadline collision, owner resolved, distinct size ≤ five, every member
	 * ACTIVE, none already teamed). For {@code ownerEdit}, reservations held by the
	 * owner's own team are ignored; see
	 * {@link StudentTeamQuery#teamedStudentIdsExcludingOwner}.
	 */
	private UUID enqueueTeamOp(UUID ownerId, UUID courseId, UUID projectId, List<UUID> memberIds,
			boolean ownerEdit) {
		// A missing course has no active enrollments; reuse the enrollment rejection.
		courseRepository.lockById(courseId).orElseThrow(() -> reject("studentTeam.ownerNotActive"));
		// "No project" in the form submits null; reject it like any project outside the course.
		boolean projectInCourse = projectId != null && projectRepository.findById(projectId)
				.map(project -> courseId.equals(project.getCourseId()))
				.orElse(false);
		if (!projectInCourse) {
			throw reject("studentTeam.projectNotInCourse");
		}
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

		Set<UUID> teamedStudentIds = ownerEdit
				? studentTeamQuery.teamedStudentIdsExcludingOwner(courseId, ownerId)
				: studentTeamQuery.teamedStudentIds(courseId);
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
		log.info("enqueueTeamOp: enqueued IMPORT_TEAMS op={} project={} owner={} members={}",
				saved.getId(), projectId, ownerId, distinctMembers.size());

		return saved.getId();
	}

	/**
	 * Cancel the owner's own team in the course ("withdraw"). The team is found via
	 * {@link StudentTeamQuery#myTeam} (per-student, so a non-owner naturally finds no
	 * team they own). A PENDING team is cancelled by deleting its {@code IMPORT_TEAMS}
	 * operation through {@link ServerOperationService#delete}, which re-checks ownership
	 * so a non-owner can never cancel someone else's request.
	 *
	 * @throws ResponseStatusException {@code UNPROCESSABLE_ENTITY} with key
	 *     {@code studentTeam.noTeam} if the caller owns no team in the course, or
	 *     {@code studentTeam.withdrawProvisionedUnsupported} for a PROVISIONED team
	 *     (detaching a provisioned team is a later client-driven re-import, out of scope).
	 */
	public void withdraw(UUID ownerId, UUID courseId) {
		StudentTeamView team = studentTeamQuery.myTeam(ownerId, courseId)
				.orElseThrow(() -> reject("studentTeam.noTeam"));

		if (team.status() == StudentTeamView.Status.PENDING) {
			UUID opId = ownerPendingTeamOpId(ownerId, courseId)
					.orElseThrow(() -> reject("studentTeam.noTeam"));
			// The PENDING status above came from an unlocked read; an admin may have approved
			// since. Re-check under the row lock so an approved op is never deleted.
			String current = serverOperationRepository.lockStatusById(opId).orElse(null);
			if (ServerOperationStatus.APPROVED.name().equals(current)) {
				throw reject("studentTeam.withdrawApprovedUnsupported");
			}
			if (!ServerOperationStatus.PENDING.name().equals(current)) {
				throw reject("studentTeam.noTeam");
			}
			// delete() re-checks ownership (requestedBy == ownerId) and cancels the request.
			serverOperationService.delete(opId, ownerId);
			log.info("withdraw: cancelled pending team op={} owner={} course={}", opId, ownerId, courseId);
			return;
		}

		if (team.status() == StudentTeamView.Status.APPROVED && !ownerId.equals(team.ownerId())) {
			// Only the owner may withdraw; a member has no team of their own to withdraw.
			throw reject("studentTeam.noTeam");
		}
		if (team.status() == StudentTeamView.Status.APPROVED) {
			// The client may already be executing it; deleting it now could orphan Linux state.
			throw reject("studentTeam.withdrawApprovedUnsupported");
		}

		// PROVISIONED: detaching a real team from its project is a client-driven re-import
		// handled by a later task; refuse explicitly rather than silently no-op.
		throw reject("studentTeam.withdrawProvisionedUnsupported");
	}

	/**
	 * The id of the owner's current PENDING {@code IMPORT_TEAMS} operation in the course,
	 * if any. Found among the owner's PENDING ops, filtered to {@code IMPORT_TEAMS} whose
	 * linked project belongs to {@code courseId}. Most-recent first (the repository orders
	 * by created-at desc).
	 */
	private Optional<UUID> ownerPendingTeamOpId(UUID ownerId, UUID courseId) {
		for (ServerOperation op : serverOperationRepository
				.findByRequestedByAndStatusOrderByCreatedAtDesc(ownerId, ServerOperationStatus.PENDING)) {
			if (op.getType() != ServerOperationType.IMPORT_TEAMS) {
				continue;
			}
			UUID projectId = serverOperationProjectRepository.findByOperationId(op.getId())
					.map(ServerOperationProject::getProjectId)
					.orElse(null);
			if (projectId == null) {
				continue;
			}
			boolean inCourse = projectRepository.findById(projectId)
					.map(project -> courseId.equals(project.getCourseId()))
					.orElse(false);
			if (inCourse) {
				return Optional.of(op.getId());
			}
		}
		return Optional.empty();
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
		// The target was checked against the course already. If the existing project's deadline
		// is unresolvable, we cannot compare them, so treat that as "no collision".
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
