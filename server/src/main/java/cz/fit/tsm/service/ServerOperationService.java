package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ServerOperationResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.FirewallRules;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationTeamRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.validation.StudentLogin;

@Service
public class ServerOperationService {

	private static final Logger log = LoggerFactory.getLogger(ServerOperationService.class);

	private final ServerOperationRepository serverOperationRepository;
	private final ServerOperationCourseRepository serverOperationCourseRepository;
	private final ServerOperationProjectRepository serverOperationProjectRepository;
	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final StudentImportService studentImportService;
	private final TeamImportService teamImportService;
	private final TeamProvisioningView teamProvisioningView;
	private final StudentDeletionView studentDeletionView;
	private final FolderProvisioningView folderProvisioningView;
	private final SubmissionScanView submissionScanView;
	private final CourseArchiveView courseArchiveView;
	private final EnrollmentRepository enrollmentRepository;
	private final ServerOperationTeamRepository serverOperationTeamRepository;
	private final FirewallRulesRepository firewallRulesRepository;
	private final AuditService auditService;
	private final StudentEmailService studentEmailService;
	private final PasswordResetTokenService passwordResetTokenService;
	private final SshRecoveryEmailService sshRecoveryEmailService;
	private final StudentProvisioningService studentProvisioningService;
	private final StudentProvisioningView studentProvisioningView;

	public ServerOperationService(ServerOperationRepository serverOperationRepository,
			ServerOperationCourseRepository serverOperationCourseRepository,
			ServerOperationProjectRepository serverOperationProjectRepository,
			CourseRepository courseRepository,
			UserRepository userRepository,
			StudentImportService studentImportService,
			TeamImportService teamImportService,
			TeamProvisioningView teamProvisioningView,
			StudentDeletionView studentDeletionView,
			FolderProvisioningView folderProvisioningView,
			SubmissionScanView submissionScanView,
			EnrollmentRepository enrollmentRepository,
			ServerOperationTeamRepository serverOperationTeamRepository,
			FirewallRulesRepository firewallRulesRepository,
			AuditService auditService,
			StudentEmailService studentEmailService,
			CourseArchiveView courseArchiveView,
			PasswordResetTokenService passwordResetTokenService,
			SshRecoveryEmailService sshRecoveryEmailService,
			StudentProvisioningService studentProvisioningService,
			StudentProvisioningView studentProvisioningView) {
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationCourseRepository = serverOperationCourseRepository;
		this.serverOperationProjectRepository = serverOperationProjectRepository;
		this.courseRepository = courseRepository;
		this.userRepository = userRepository;
		this.studentImportService = studentImportService;
		this.teamImportService = teamImportService;
		this.teamProvisioningView = teamProvisioningView;
		this.studentDeletionView = studentDeletionView;
		this.folderProvisioningView = folderProvisioningView;
		this.submissionScanView = submissionScanView;
		this.enrollmentRepository = enrollmentRepository;
		this.serverOperationTeamRepository = serverOperationTeamRepository;
		this.firewallRulesRepository = firewallRulesRepository;
		this.auditService = auditService;
		this.studentEmailService = studentEmailService;
		this.courseArchiveView = courseArchiveView;
		this.passwordResetTokenService = passwordResetTokenService;
		this.sshRecoveryEmailService = sshRecoveryEmailService;
		this.studentProvisioningService = studentProvisioningService;
		this.studentProvisioningView = studentProvisioningView;
	}

	@Transactional(readOnly = true)
	public List<ServerOperationResponse> listAll() {
		return toResponses(serverOperationRepository.findAllByOrderByCreatedAtDesc());
	}

	@Transactional(readOnly = true)
	public List<ServerOperationResponse> listByStatus(ServerOperationStatus status) {
		return toResponses(serverOperationRepository.findByStatusOrderByCreatedAtDesc(status));
	}

	@Transactional(readOnly = true)
	public ServerOperationResponse get(UUID operationId) {
		return toResponses(List.of(require(operationId))).getFirst();
	}

	@Transactional(readOnly = true)
	public List<ServerOperationResponse> listForRequester(UUID requesterId) {
		return toResponses(serverOperationRepository.findByRequestedByOrderByCreatedAtDesc(requesterId));
	}

	@Transactional(readOnly = true)
	public List<ServerOperationResponse> listForRequester(UUID requesterId, ServerOperationStatus status) {
		return toResponses(serverOperationRepository.findByRequestedByAndStatusOrderByCreatedAtDesc(requesterId, status));
	}

	@Transactional(readOnly = true)
	public ServerOperation require(UUID operationId) {
		return serverOperationRepository.findById(operationId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Operation not found"));
	}

	@Transactional(readOnly = true)
	public ServerOperation requireOwned(UUID operationId, UUID requesterId) {
		return serverOperationRepository.findByIdAndRequestedBy(operationId, requesterId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Operation not found"));
	}

	@Transactional
	public void approve(UUID operationId, UUID adminId) {
		ServerOperation operation = require(operationId);
		assertPending(operation);
		operation.markApproved(adminId);
		serverOperationRepository.save(operation);
		// PROVISION_FOLDERS links its course DIRECTLY but must never own course
		// status (folders are a pure client side-effect). The other course-linked
		// ops drive the course lifecycle, so only they sync here.
		if (ownsCourseStatus(operation.getType())) {
			syncLinkedCourseStatus(operationId, CourseStatus.APPROVED);
		}
		auditService.record(adminId, auditAction("GENERATED", operation));
		log.info("approve: op={} admin={} type={}", operationId, adminId, operation.getType());
	}

	@Transactional
	public void reject(UUID operationId, UUID adminId) {
		ServerOperation operation = require(operationId);
		assertPending(operation);
		operation.markRejected();
		serverOperationRepository.save(operation);
		// See approve(): folder provisioning / submission scan never mutate the linked course.
		if (ownsCourseStatus(operation.getType())) {
			syncLinkedCourseStatus(operationId, CourseStatus.REJECTED);
		}
		log.info("reject: op={} admin={}", operationId, adminId);
	}

	/**
	 * Whether an op's approve/reject drives its linked course's lifecycle status.
	 * PROVISION_FOLDERS and SCAN_SUBMISSIONS link a course DIRECTLY but are pure
	 * client side-effects (folder creation / read-only scan), so they must never
	 * own course status.
	 */
	private static boolean ownsCourseStatus(ServerOperationType type) {
		return type != ServerOperationType.PROVISION_FOLDERS
				&& type != ServerOperationType.SCAN_SUBMISSIONS
				&& type != ServerOperationType.ARCHIVE_COURSE
				&& type != ServerOperationType.UNARCHIVE_COURSE
				&& type != ServerOperationType.PROVISION_STUDENTS;
	}

	@Transactional
	public ServerOperationResponse reportExecutionFeedback(UUID operationId, boolean success, String executionResult, List<String> provisionedLogins) {
		ServerOperation operation = require(operationId);
		if (operation.getType() == ServerOperationType.PROVISION_STUDENTS) {
			studentProvisioningService.applyFeedback(operationId, success, executionResult, provisionedLogins);
			ServerOperation updated = require(operationId);
			if (updated.isCompleted()) {
				auditService.record(updated.getApprovedBy(), auditAction("CONFIRMED", updated));
			}
			log.info("reportExecutionFeedback: op={} success={} type={}", operationId, success,
					updated.getType());
			return get(operationId);
		}
		boolean legacyImport = operation.getType() == ServerOperationType.IMPORT_STUDENTS;
		if (legacyImport) {
			String lockedStatus = serverOperationRepository.lockStatusById(operationId)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Operation not found"));
			if (!ServerOperationStatus.APPROVED.name().equals(lockedStatus)) {
				throw new ResponseStatusException(HttpStatus.CONFLICT,
						"Only approved operations can receive execution feedback");
			}
		}
		else {
			assertApproved(operation);
		}
		String result = blankToNull(executionResult);
		// F12 feedback-time read-only guard (Review Focus #3): a mutating op that was
		// approved just BEFORE its course was archived must not be applied to the now-
		// archived course. Record it failed/skipped instead of mutating. The ARCHIVE/
		// UNARCHIVE ops themselves are of course exempt (they ARE the archive).
		if (success && mutatesCourseState(operation.getType()) && linkedCourseArchived(operationId)) {
			operation.markFailed("operation.skipped.courseArchived");
			serverOperationRepository.save(operation);
			log.warn("reportExecutionFeedback: skipped mutating op={} type={} — course is archived",
					operationId, operation.getType());
			return get(operationId);
		}
		if (success) {
			if (operation.getType() == ServerOperationType.IMPORT_STUDENTS) {
				LegacyConfirmation confirmation = validateLegacyImportConfirmation(operation, provisionedLogins);
				if (!confirmation.valid()) {
					operation.markFailed(confirmation.recoveryText());
					serverOperationRepository.save(operation);
					log.warn("reportExecutionFeedback: incomplete legacy import confirmation op={}", operationId);
					return get(operationId);
				}
				StudentImportService.ImportExecutionResult importResult = null;
				try {
					Course course = linkedCourse(operationId);
					if (course == null) {
						throw new IllegalStateException("IMPORT_STUDENTS operation " + operationId + " has no linked course");
					}
					UUID courseId = course.getId();
					importResult = studentImportService.executeApproved(courseId, operation,
							confirmation.expectedLogins());
					boolean webRowsFailed = importResult.reconciliationError() != null
							|| (importResult.response() != null && importResult.response().errors() > 0);
					if (webRowsFailed) {
						operation.markFailed(StudentImportExecutionResultCodec.encode(importResult));
					}
					else {
						operation.markCompleted(IssuedCredentialCodec.encode(importResult.credentials()));
					}
				}
				// Legacy row changes commit independently; a failure records FAILED
				// without rolling back rows already applied or failing the course.
				// OS-only recovery is the only recovery path; never replay CSV data.
				catch (RuntimeException ex) {
					log.error("reportExecutionFeedback: import execution failed for op={}: {}", operationId, ex.toString());
					operation.markFailed("Import execution failed: " + ex.getMessage());
				}
				if (importResult != null) {
					// Schedule newly issued credentials once, only if this feedback commits.
					studentEmailService.sendCredentialEmailsAfterCommit(operation.getId(),
							importResult.credentials());
				}
			}
			else if (operation.getType() == ServerOperationType.IMPORT_TEAMS) {
				try {
					UUID projectId = serverOperationProjectRepository.findByOperationId(operationId)
							.map(ServerOperationProject::getProjectId)
							.orElseThrow(() -> new IllegalStateException(
									"IMPORT_TEAMS operation " + operationId + " has no linked project"));
					// Same null-means-nobody coercion as IMPORT_STUDENTS: on the feedback path a
					// missing provisionedLogins must import NOBODY, not everybody.
					List<String> effectiveLogins = provisionedLogins != null ? provisionedLogins : List.of();
					teamImportService.executeApproved(projectId, operation, effectiveLogins);
					operation.markCompleted(result);
				}
				catch (TeamImportConflictException ex) {
					// The inner import transaction checked under the course lock and rolled back.
					operation.markFailed("operation.skipped.memberAlreadyTeamed");
					log.warn("reportExecutionFeedback: skipped team op={} — member already teamed", operationId);
				}
				// The inner transaction rolls back on execution failure; record FAILED here.
				// Database rollback cannot undo OS changes already applied by the client.
				catch (RuntimeException ex) {
					log.error("reportExecutionFeedback: team import execution failed for op={}: {}", operationId, ex.toString());
					operation.markFailed("Import execution failed: " + ex.getMessage());
				}
			}
			else if (operation.getType() == ServerOperationType.DELETE_STUDENTS) {
				try {
					Course course = linkedCourse(operationId);
					if (course == null) {
						throw new IllegalStateException("DELETE_STUDENTS operation " + operationId + " has no linked course");
					}
					UUID courseId = course.getId();
					// Null-means-nobody coercion (same as IMPORT_STUDENTS): a missing
					// provisionedLogins deactivates NOBODY, not everybody.
					List<String> effectiveLogins = provisionedLogins != null ? provisionedLogins : List.of();
					// One timestamp for the whole operation so every row withdrawn by THIS
					// delete shares a single status_updated_at (the audit can group "withdrawn
					// by op X" by timestamp; mirrors the archive/unarchive loops).
					java.time.Instant withdrawnAt = java.time.Instant.now();
					for (String login : effectiveLogins) {
						User user = userRepository.findByUsername(login).orElse(null);
						if (user == null) {
							continue; // already gone from DB — skip
						}
						// INTEGRITY GATE: only act on a user still MARKED_FOR_REMOVAL AND
						// still enrolled in THIS course. (Defends against a stale/wrong
						// login in the feedback flipping an unrelated active user.)
						if (user.getStatus() != UserStatus.MARKED_FOR_REMOVAL) {
							continue;
						}
						if (!enrollmentRepository.existsByCourseIdAndStudentId(courseId, user.getId())) {
							continue;
						}
						// F17: this course lets go of the student. Flip THIS course's
						// enrollment to WITHDRAWN (keep the row — it is the audit history
						// of who was in the course before withdrawing). Do NOT delete it.
						enrollmentRepository.findByCourseIdAndStudentId(courseId, user.getId())
								.ifPresent(enrollment -> {
									enrollment.withdraw(withdrawnAt);
									enrollmentRepository.save(enrollment);
								});
						// Deactivate the GLOBAL account only if the student is ACTIVE in NO
						// other course — otherwise the OS account is still needed there (so
						// StudentDeletionView dropped the login and nothing was deleted on
						// disk) and the user must stay able to authenticate. One course
						// letting go never severs access to the others.
						if (!enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
								user.getId(), EnrollmentStatus.ACTIVE, courseId)) {
							user.deactivate();
							userRepository.save(user);
						}
					}
					operation.markCompleted(result);
				}
				// On a mid-loop failure we mark the op FAILED but do NOT roll back:
				// logins already deactivated earlier in the loop had their OS accounts
				// genuinely deleted (the client reported them), so committing their
				// INACTIVE state keeps the DB aligned with disk. A new DELETE_STUDENTS
				// op handles any remaining logins. (Same pattern as IMPORT_STUDENTS.)
				catch (RuntimeException ex) {
					log.error("reportExecutionFeedback: delete execution failed for op={}: {}", operationId, ex.toString());
					operation.markFailed("Delete execution failed: " + ex.getMessage());
					syncLinkedCourseStatus(operationId, CourseStatus.FAILED);
				}
			}
			else if (operation.getType() == ServerOperationType.PROVISION_FOLDERS) {
				// Folders are a client side-effect: no DB mutation to apply, and
				// the linked course must NOT be flipped to SYNCED (unlike the
				// course-lifecycle ops below). Just record the result.
				operation.markCompleted(result);
			}
			else if (operation.getType() == ServerOperationType.WRITE_FIREWALL_RULES) {
				// Firewall files are a client side-effect (no course status). Record
				// the result and flip the team's last_write_status to WRITTEN, unless a
				// newer save has already superseded this op (staleness guard).
				operation.markCompleted(result);
				applyFirewallWriteStatus(operation, "WRITTEN");
			}
			else if (operation.getType() == ServerOperationType.ARCHIVE_COURSE) {
				// F12: the client confirmed the student accounts are locked. Only now
				// does the course leave the active list — stamp archived_at. Does NOT
				// own course status (excluded from ownsCourseStatus).
				operation.markCompleted(result);
				Course course = linkedCourse(operationId);
				if (course != null) {
					course.archive(java.time.Instant.now());
					courseRepository.save(course);
					// F17: this course finished for its ACTIVE students — flip their
					// enrollments to COMPLETED (rows kept). COMPLETED is reached ONLY
					// via archive; it marks "done here", independent of the OS-account
					// lock (which is cross-course-aware). Archived courses' enrollments
					// being COMPLETED (not ACTIVE) is what auto-excludes them from the
					// "ACTIVE in another course" checks elsewhere.
					java.time.Instant archivedAt = java.time.Instant.now();
					for (Enrollment enrollment : enrollmentRepository
							.findByCourseIdAndStatus(course.getId(), EnrollmentStatus.ACTIVE)) {
						enrollment.complete(archivedAt);
						enrollmentRepository.save(enrollment);
					}
				}
			}
			else if (operation.getType() == ServerOperationType.UNARCHIVE_COURSE) {
				// F12 mirror: accounts unlocked — clear archived_at so the course
				// returns to the active list.
				operation.markCompleted(result);
				Course course = linkedCourse(operationId);
				if (course != null) {
					course.unarchive();
					courseRepository.save(course);
					// F17: reverse the archive's enrollment flip — COMPLETED-by-archive
					// rows return to ACTIVE. WITHDRAWN rows (deliberate removals) are
					// NOT touched: unarchiving does not re-enroll a student who was
					// explicitly deregistered.
					java.time.Instant reactivatedAt = java.time.Instant.now();
					for (Enrollment enrollment : enrollmentRepository
							.findByCourseIdAndStatus(course.getId(), EnrollmentStatus.COMPLETED)) {
						enrollment.reactivate(reactivatedAt);
						enrollmentRepository.save(enrollment);
					}
				}
			}
			else if (operation.getType() == ServerOperationType.RECOVER_SSH_LOCKOUT) {
				// F18: the root cron already unlocked the account on the Linux box
				// (N1 — the server never shells out). All the server does now is
				// issue a one-time set-password token and email the student the
				// link, then audit. A missing email is NOT a failure: the account
				// is already unlocked, so we complete and audit "(no email)".
				recoverSshLockout(operation, result);
			}
			else {
				operation.markCompleted(result);
				applySuccessfulExecution(operation);
			}
		}
		else if (operation.getType() == ServerOperationType.PROVISION_FOLDERS
				|| operation.getType() == ServerOperationType.SCAN_SUBMISSIONS) {
			// Failure: mark FAILED but leave the linked course untouched —
			// folder provisioning and the read-only submission scan never own course
			// status (both are excluded from ownsCourseStatus), so a failing client run
			// must not flip the course to FAILED through the generic branch below.
			operation.markFailed(result);
		}
		else if (operation.getType() == ServerOperationType.WRITE_FIREWALL_RULES) {
			// Failure: mark FAILED and flip the team's last_write_status to FAILED
			// (no course status); the teacher can re-save to re-enqueue.
			operation.markFailed(result);
			applyFirewallWriteStatus(operation, "FAILED");
		}
		else if (operation.getType() == ServerOperationType.ARCHIVE_COURSE
				|| operation.getType() == ServerOperationType.UNARCHIVE_COURSE) {
			// F12 failure: the (un)lock did not complete. Mark FAILED and leave the
			// course's archived_at exactly as it was — do NOT touch course status.
			// The teacher re-runs (idempotent) to retry any stragglers.
			operation.markFailed(result);
		}
		else if (operation.getType() == ServerOperationType.RECOVER_SSH_LOCKOUT) {
			// F18 failure: the unlock did not complete on the Linux box. Mark FAILED;
			// issue no token and send no email (nothing to recover). Links no course,
			// so no course-status sync. The watcher re-reports on the next tick.
			operation.markFailed(result);
		}
		else if (operation.getType() == ServerOperationType.IMPORT_STUDENTS) {
			operation.markFailed(legacyRecoveryMessage(operation, provisionedLogins));
		}
		else {
			operation.markFailed(result);
			syncLinkedCourseStatus(operationId, CourseStatus.FAILED);
		}
		serverOperationRepository.save(operation);
		// Audit CONFIRMED only when the op actually ended COMPLETED — several
		// import/delete paths enter the success block and then markFailed, so we
		// key off the terminal status, never the success flag.
		// RECOVER_SSH_LOCKOUT self-audits a login-specific "RECOVERED ..." line in
		// recoverSshLockout(); it must NOT also fire the generic CONFIRMED tail, or
		// the F15 log would show two rows per recovery and muddy the "(no email)"
		// distinction. Every other completed op relies solely on this tail.
		if (operation.isCompleted()
				&& operation.getType() != ServerOperationType.RECOVER_SSH_LOCKOUT) {
			auditService.record(operation.getApprovedBy(), auditAction("CONFIRMED", operation));
		}
		log.info("reportExecutionFeedback: op={} success={} type={}",
			operationId, success, operation.getType());
		return get(operationId);
	}

	@Transactional
	public void delete(UUID operationId, UUID requesterId) {
		ServerOperation operation = requireOwned(operationId, requesterId);
		assertEditable(operation);
		Course course = linkedCourse(operationId, requesterId);

		if (operation.getType() == ServerOperationType.CREATE_COURSE) {
			if (course != null && course.isSynced()) {
				log.warn("delete: blocked synced course={} op={} requester={}", course.getId(), operationId, requesterId);
				throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot remove a request for a synced course");
			}
			serverOperationRepository.delete(operation);
			if (course != null) {
				courseRepository.delete(course);
			}
			log.info("delete: removed create op={} course={} requester={}",
					operationId, course != null ? course.getId() : null, requesterId);
			return;
		}

		serverOperationRepository.delete(operation);
		if (operation.getType() == ServerOperationType.UPDATE_COURSE
				&& course != null
				&& course.isPending()
				&& !hasOtherPendingOps(course.getId(), operationId)) {
			course.markSynced();
			courseRepository.save(course);
		}
		log.info("delete: removed op={} type={} requester={}", operationId, operation.getType(), requesterId);
	}

	static void assertEditable(ServerOperation operation) {
		if (operation.isCompleted()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Completed operations cannot be changed");
		}
	}

	static void assertPending(ServerOperation operation) {
		if (operation.getStatus() != ServerOperationStatus.PENDING) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Only pending operations can be decided");
		}
	}

	static void assertApproved(ServerOperation operation) {
		if (operation.getStatus() != ServerOperationStatus.APPROVED) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Only approved operations can receive execution feedback");
		}
	}

	/**
	 * Flip the team's firewall last_write_status to {@code status} for a
	 * WRITE_FIREWALL_RULES op's feedback, unless a newer save has already
	 * superseded this op (the row's updatedAt is strictly after the op's
	 * createdAt). The DB row is the source of truth; a stale late feedback must
	 * never stomp a fresher save's PENDING state.
	 */
	private void applyFirewallWriteStatus(ServerOperation operation, String status) {
		UUID teamId = serverOperationTeamRepository.findByOperationId(operation.getId())
				.map(link -> link.getTeamId())
				.orElse(null);
		if (teamId == null) {
			log.warn("applyFirewallWriteStatus: op={} has no linked team — skipping status flip", operation.getId());
			return;
		}
		FirewallRules row = firewallRulesRepository.findByTeamId(teamId).orElse(null);
		if (row == null) {
			log.warn("applyFirewallWriteStatus: no firewall_rules row for team={} (op={}) — skipping", teamId, operation.getId());
			return;
		}
		if (row.getUpdatedAt() != null && operation.getCreatedAt() != null
				&& row.getUpdatedAt().isAfter(operation.getCreatedAt())) {
			log.info("applyFirewallWriteStatus: op={} is stale (row updated {} after op created {}) — not stomping",
					operation.getId(), row.getUpdatedAt(), operation.getCreatedAt());
			return;
		}
		row.setLastWriteStatus(status);
		firewallRulesRepository.save(row);
	}

	private void applySuccessfulExecution(ServerOperation operation) {
		Course course = linkedCourse(operation.getId());
		if (course == null) {
			return;
		}
		if (operation.getType() == ServerOperationType.DELETE_COURSE) {
			courseRepository.delete(course);
			return;
		}
		course.markSynced();
		courseRepository.save(course);
	}

	private List<ServerOperationResponse> toResponses(List<ServerOperation> operations) {
		Map<UUID, User> users = userRepository.findAllById(userIds(operations)).stream()
				.collect(Collectors.toMap(User::getId, Function.identity()));
		Map<UUID, String> courseNames = loadLinkedCourseNames(operations);
		Map<UUID, String> courseAcademicYears = loadLinkedCourseAcademicYears(operations);
		Map<UUID, Map<String, Object>> teamProvisioning = loadTeamProvisioning(operations);
		Map<UUID, Map<String, Object>> deletionProvisioning = loadDeletionProvisioning(operations);
		Map<UUID, Map<String, Object>> folderProvisioning = loadFolderProvisioning(operations);
		Map<UUID, Map<String, Object>> submissionScan = loadSubmissionScan(operations);
		Map<UUID, Map<String, Object>> archiveProvisioning = loadArchiveProvisioning(operations);
		Map<UUID, Map<String, Object>> studentProvisioning = loadStudentProvisioning(operations);
		return operations.stream()
				.map(op -> ServerOperationResponse.from(
						op,
						displayName(users.get(op.getRequestedBy())),
						displayName(users.get(op.getApprovedBy())),
						courseNames.get(op.getId()),
						courseAcademicYears.get(op.getId()),
						teamProvisioning.get(op.getId()),
						deletionProvisioning.get(op.getId()),
						folderProvisioning.get(op.getId()),
						submissionScan.get(op.getId()),
						archiveProvisioning.get(op.getId()),
						studentProvisioning.get(op.getId())))
				.toList();
	}

	private void syncLinkedCourseStatus(UUID operationId, CourseStatus status) {
		Course course = linkedCourse(operationId);
		if (course == null) {
			return;
		}
		if (status == CourseStatus.APPROVED) {
			course.markApproved();
		}
		else if (status == CourseStatus.REJECTED) {
			course.markRejected();
		}
		else if (status == CourseStatus.FAILED) {
			course.markFailed();
		}
		courseRepository.save(course);
	}

	private record LegacyConfirmation(boolean valid, List<String> expectedLogins, String recoveryText) {
	}

	private LegacyConfirmation validateLegacyImportConfirmation(ServerOperation operation,
			List<String> suppliedLogins) {
		Optional<List<String>> expectedOpt = legacyExpectedLogins(operation);
		if (expectedOpt.isEmpty()) {
			return new LegacyConfirmation(false, List.of(),
					legacyRecoveryText(List.of(), Set.of(), "invalid_configuration"));
		}
		List<String> expected = expectedOpt.get();
		Set<String> expectedSet = new HashSet<>(expected);
		Set<String> seen = new HashSet<>();
		boolean invalid = suppliedLogins == null;
		if (suppliedLogins != null) {
			for (String login : suppliedLogins) {
				if (login == null || !expectedSet.contains(login) || !seen.add(login)) {
					invalid = true;
				}
			}
		}
		Set<String> recognized = new HashSet<>();
		if (suppliedLogins != null) {
			for (String login : suppliedLogins) {
				if (login != null && expectedSet.contains(login)) {
					recognized.add(login);
				}
			}
		}
		boolean exact = !invalid && suppliedLogins != null && seen.size() == expected.size();
		if (!exact) {
			String reason = invalid ? "invalid_confirmation" : "incomplete_confirmation";
			return new LegacyConfirmation(false, List.of(), legacyRecoveryText(expected, recognized, reason));
		}
		return new LegacyConfirmation(true, expected, null);
	}

	private String legacyRecoveryMessage(ServerOperation operation, List<String> suppliedLogins) {
		Optional<List<String>> expectedOpt = legacyExpectedLogins(operation);
		if (expectedOpt.isEmpty()) {
			return legacyRecoveryText(List.of(), Set.of(), "invalid_configuration");
		}
		List<String> expected = expectedOpt.get();
		Set<String> expectedSet = new HashSet<>(expected);
		Set<String> recognized = new HashSet<>();
		if (suppliedLogins != null) {
			for (String login : suppliedLogins) {
				if (login != null && expectedSet.contains(login)) {
					recognized.add(login);
				}
			}
		}
		return legacyRecoveryText(expected, recognized, "reported_failure");
	}

	private static Optional<List<String>> legacyExpectedLogins(ServerOperation operation) {
		try {
			List<ParsedStudentRow> rows = StudentImportPayload.decodeRows(operation.getPayload());
			if (rows == null || rows.isEmpty()) {
				return Optional.empty();
			}
			List<String> expected = new ArrayList<>();
			Set<String> unique = new HashSet<>();
			for (ParsedStudentRow row : rows) {
				if (row == null || !StudentLogin.matches(row.login()) || !unique.add(row.login())) {
					return Optional.empty();
				}
				expected.add(row.login());
			}
			return Optional.of(List.copyOf(expected));
		}
		catch (RuntimeException ex) {
			return Optional.empty();
		}
	}

	private static String legacyRecoveryText(List<String> expected, Set<String> recognized, String reason) {
		List<String> confirmed = expected.stream().filter(recognized::contains).toList();
		List<String> unconfirmed = expected.stream().filter(login -> !recognized.contains(login)).toList();
		StringBuilder text = new StringBuilder("Legacy student provisioning did not complete (")
				.append(reason).append(").");
		if (!confirmed.isEmpty()) {
			text.append(" Confirmed successes: ").append(String.join(", ", confirmed)).append(".");
		}
		if (!unconfirmed.isEmpty()) {
			text.append(" Unconfirmed logins: ").append(String.join(", ", unconfirmed)).append(".");
		}
		text.append(" Recovery required: inspect partial host changes, register the intended current roster in the web app, ")
				.append("then approve/run separate Linux student provisioning; do not replay a partial CSV import.");
		return text.toString();
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}

	private Course linkedCourse(UUID operationId) {
		return serverOperationCourseRepository.findByOperationId(operationId)
				.map(ServerOperationCourse::getCourseId)
				.flatMap(courseRepository::findById)
				.orElse(null);
	}

	private Course linkedCourse(UUID operationId, UUID requesterId) {
		return serverOperationCourseRepository.findByOperationId(operationId)
				.map(ServerOperationCourse::getCourseId)
				.flatMap(courseId -> courseRepository.findByIdAndTeacherId(courseId, requesterId))
				.orElse(null);
	}

	/** True if the op's linked course exists and is archived (F12 read-only guard). */
	private boolean linkedCourseArchived(UUID operationId) {
		Course course = linkedCourse(operationId);
		return course != null && course.isArchived();
	}

	/**
	 * Op types whose feedback mutates the linked <em>course's</em> state and so
	 * must be skipped (feedback-time read-only guard, §6.9 layer 2) when the
	 * linked course is archived. These are exactly the types that link a
	 * {@code ServerOperationCourse} — {@link #linkedCourseArchived} resolves the
	 * course through that link.
	 *
	 * <p>The ARCHIVE_COURSE / UNARCHIVE_COURSE ops are deliberately NOT here —
	 * they are the archive itself.
	 *
	 * <p>WRITE_FIREWALL_RULES is also NOT here: a firewall op links a
	 * <em>team</em> ({@code ServerOperationTeam}), not a course, so
	 * {@code linkedCourseArchived} could never resolve its course and this guard
	 * would silently no-op for it — a false sense of coverage. Firewall writes on
	 * an archived course are instead refused at request time by
	 * {@link CourseMutationGuard} (layer 1, in {@code FirewallRuleService}). The
	 * only residual window — an already-APPROVED firewall op whose course is
	 * archived before its feedback arrives — merely flips the team's
	 * {@code last_write_status}; no student/account data is mutated.
	 */
	private static boolean mutatesCourseState(ServerOperationType type) {
		return type == ServerOperationType.IMPORT_STUDENTS
				|| type == ServerOperationType.DELETE_STUDENTS
				|| type == ServerOperationType.PROVISION_FOLDERS;
	}

	private boolean hasOtherPendingOps(UUID courseId, UUID excludedOperationId) {
		return serverOperationCourseRepository.findAllByCourseId(courseId).stream()
				.map(ServerOperationCourse::getOperationId)
				.filter(id -> !id.equals(excludedOperationId))
				.map(serverOperationRepository::findById)
				.flatMap(Optional::stream)
				.anyMatch(op -> !op.isCompleted());
	}

	private Map<UUID, String> loadLinkedCourseNames(Collection<ServerOperation> operations) {
		if (operations.isEmpty()) {
			return Map.of();
		}
		List<ServerOperationCourse> links = serverOperationCourseRepository.findAllByOperationIdIn(
				operations.stream().map(ServerOperation::getId).toList());
		if (links.isEmpty()) {
			return Map.of();
		}
		Map<UUID, Course> courses = courseRepository.findAllById(
				links.stream().map(ServerOperationCourse::getCourseId).toList()).stream()
				.collect(Collectors.toMap(Course::getId, Function.identity()));
		return links.stream()
				.filter(link -> courses.containsKey(link.getCourseId()))
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						link -> courses.get(link.getCourseId()).getName(),
						(left, right) -> left));
	}

	private Map<UUID, String> loadLinkedCourseAcademicYears(Collection<ServerOperation> operations) {
		if (operations.isEmpty()) {
			return Map.of();
		}
		List<ServerOperationCourse> links = serverOperationCourseRepository.findAllByOperationIdIn(
				operations.stream().map(ServerOperation::getId).toList());
		if (links.isEmpty()) {
			return Map.of();
		}
		Map<UUID, Course> courses = courseRepository.findAllById(
				links.stream().map(ServerOperationCourse::getCourseId).toList()).stream()
				.collect(Collectors.toMap(Course::getId, Function.identity()));
		return links.stream()
				.filter(link -> courses.containsKey(link.getCourseId()))
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						link -> courses.get(link.getCourseId()).getAcademicYear(),
						(left, right) -> left));
	}

	/**
	 * Resolves the per-operation teams provisioning block for every IMPORT_TEAMS
	 * op, LIVE from the DB (never persisted). Non-team ops are absent from the map
	 * (so {@code from(...)} receives null for them). The block links each op to its
	 * project via {@link ServerOperationProjectRepository} and delegates the
	 * PII-free resolution to {@link TeamProvisioningView}.
	 */
	private Map<UUID, Map<String, Object>> loadTeamProvisioning(Collection<ServerOperation> operations) {
		List<ServerOperation> teamOps = operations.stream()
				.filter(op -> op.getType() == ServerOperationType.IMPORT_TEAMS)
				.toList();
		if (teamOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, UUID> projectByOperation = serverOperationProjectRepository
				.findAllByOperationIdIn(teamOps.stream().map(ServerOperation::getId).toList()).stream()
				.collect(Collectors.toMap(
						ServerOperationProject::getOperationId,
						ServerOperationProject::getProjectId,
						(left, right) -> left));
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : teamOps) {
			UUID projectId = projectByOperation.get(op.getId());
			if (projectId == null) {
				continue;
			}
			Map<String, Object> block = teamProvisioningView.build(op.getPayload(), projectId);
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	private Map<UUID, Map<String, Object>> loadDeletionProvisioning(Collection<ServerOperation> operations) {
		List<ServerOperation> deleteOps = operations.stream()
			.filter(op -> op.getType() == ServerOperationType.DELETE_STUDENTS)
			.toList();
		if (deleteOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : deleteOps) {
			Map<String, Object> block = studentDeletionView.build(op);
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	/**
	 * Resolves the PROVISION_FOLDERS provisioning block per operation LIVE from
	 * the DB (course-linked), delegating the PII-free, enrolled-only resolution
	 * to {@link FolderProvisioningView}.
	 */
	private Map<UUID, Map<String, Object>> loadFolderProvisioning(Collection<ServerOperation> operations) {
		List<ServerOperation> folderOps = operations.stream()
				.filter(op -> op.getType() == ServerOperationType.PROVISION_FOLDERS)
				.toList();
		if (folderOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, UUID> courseByOperation = serverOperationCourseRepository
				.findAllByOperationIdIn(folderOps.stream().map(ServerOperation::getId).toList()).stream()
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						ServerOperationCourse::getCourseId,
						(left, right) -> left));
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : folderOps) {
			UUID courseId = courseByOperation.get(op.getId());
			if (courseId == null) {
				continue;
			}
			Map<String, Object> block = folderProvisioningView.build(courseId);
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	/**
	 * Resolves the ARCHIVE_COURSE/UNARCHIVE_COURSE provisioning block per operation
	 * LIVE from the DB (course-linked), delegating the PII-free ACTIVE-enrolled
	 * login resolution to {@link CourseArchiveView}. Mirrors loadFolderProvisioning.
	 */
	private Map<UUID, Map<String, Object>> loadArchiveProvisioning(Collection<ServerOperation> operations) {
		List<ServerOperation> archiveOps = operations.stream()
				.filter(op -> op.getType() == ServerOperationType.ARCHIVE_COURSE
						|| op.getType() == ServerOperationType.UNARCHIVE_COURSE)
				.toList();
		if (archiveOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, UUID> courseByOperation = serverOperationCourseRepository
				.findAllByOperationIdIn(archiveOps.stream().map(ServerOperation::getId).toList()).stream()
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						ServerOperationCourse::getCourseId,
						(left, right) -> left));
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : archiveOps) {
			UUID courseId = courseByOperation.get(op.getId());
			if (courseId == null) {
				continue;
			}
			Map<String, Object> block = courseArchiveView.build(courseId);
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	/**
	 * Resolves the PROVISION_STUDENTS provisioning block per operation LIVE from
	 * the DB (course-linked), delegating the fixed-target eligibility filtering to
	 * {@link StudentProvisioningView}. The payload stays immutable; the block is
	 * never persisted.
	 */
	private Map<UUID, Map<String, Object>> loadStudentProvisioning(Collection<ServerOperation> operations) {
		List<ServerOperation> provisioningOps = operations.stream()
				.filter(op -> op.getType() == ServerOperationType.PROVISION_STUDENTS)
				.toList();
		if (provisioningOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, UUID> courseByOperation = serverOperationCourseRepository
				.findAllByOperationIdIn(provisioningOps.stream().map(ServerOperation::getId).toList()).stream()
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						ServerOperationCourse::getCourseId,
						(left, right) -> left));
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : provisioningOps) {
			UUID courseId = courseByOperation.get(op.getId());
			if (courseId == null) {
				continue;
			}
			Map<String, Object> block = studentProvisioningView.build(courseId, op.getPayload());
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	/**
	 * Resolves the SCAN_SUBMISSIONS scan block per operation LIVE from the DB
	 * (course-linked), delegating the PII-free, id-carrying resolution to
	 * {@link SubmissionScanView}. Mirrors {@link #loadFolderProvisioning}.
	 */
	private Map<UUID, Map<String, Object>> loadSubmissionScan(Collection<ServerOperation> operations) {
		List<ServerOperation> scanOps = operations.stream()
				.filter(op -> op.getType() == ServerOperationType.SCAN_SUBMISSIONS)
				.toList();
		if (scanOps.isEmpty()) {
			return Map.of();
		}
		Map<UUID, UUID> courseByOperation = serverOperationCourseRepository
				.findAllByOperationIdIn(scanOps.stream().map(ServerOperation::getId).toList()).stream()
				.collect(Collectors.toMap(
						ServerOperationCourse::getOperationId,
						ServerOperationCourse::getCourseId,
						(left, right) -> left));
		Map<UUID, Map<String, Object>> result = new java.util.LinkedHashMap<>();
		for (ServerOperation op : scanOps) {
			UUID courseId = courseByOperation.get(op.getId());
			if (courseId == null) {
				continue;
			}
			Map<String, Object> block = submissionScanView.build(courseId);
			if (block != null) {
				result.put(op.getId(), block);
			}
		}
		return result;
	}

	private static Set<UUID> userIds(Collection<ServerOperation> operations) {
		Set<UUID> ids = new HashSet<>();
		for (ServerOperation operation : operations) {
			ids.add(operation.getRequestedBy());
			if (operation.getApprovedBy() != null) {
				ids.add(operation.getApprovedBy());
			}
		}
		return ids;
	}

	private static String displayName(User user) {
		return user == null ? null : user.getFirstName() + " " + user.getLastName();
	}

	/** Builds an audit action string, e.g. {@code GENERATED CREATE_COURSE (op 1a2b3c4d)}. */
	private static String auditAction(String verb, ServerOperation op) {
		return verb + " " + op.getType().name() + " (op " + op.getId().toString().substring(0, 8) + ")";
	}

	/**
	 * F18 completion branch: the account was already unlocked client-side. Issue a
	 * one-time set-password token, email the student the link, mark the operation
	 * COMPLETED, and audit the recovery (PII-light — login only). A student with no
	 * email on file is not a failure: the op still completes, and a distinct
	 * "(no email)" audit line records that nothing could be sent. No usable password
	 * is ever handed back — only a link the student must act on.
	 */
	private void recoverSshLockout(ServerOperation operation, String result) {
		String login = String.valueOf(operation.getPayload().get("login"));
		User student = userRepository.findByUsername(login).orElse(null);
		if (student == null) {
			// The report endpoint validated this login existed as a STUDENT; if it
			// has since vanished there is nothing to recover. Complete anyway (the
			// OS account is already unlocked) and audit the anomaly.
			operation.markCompleted(result);
			auditService.record(operation.getApprovedBy(),
					"RECOVERED ssh-lockout " + login + " (student not found)");
			log.warn("recoverSshLockout: login={} not found at feedback time — op completed", login);
			return;
		}
		if (student.getRole() != UserRole.STUDENT) {
			// S3: the account was promoted off STUDENT (e.g. to TA) between report
			// and feedback. The OS account is already unlocked, so complete — but
			// NEVER hand a set-password link to a now-staff account. No token, no
			// email; audit the anomaly so the teacher can see it.
			operation.markCompleted(result);
			auditService.record(operation.getApprovedBy(),
					"RECOVERED ssh-lockout " + login + " (not a student; no link issued)");
			log.warn("recoverSshLockout: login={} is no longer a STUDENT (role={}) — "
					+ "op completed, no link issued", login, student.getRole());
			return;
		}

		PasswordResetToken token = passwordResetTokenService.issueFor(student.getId());
		String url = passwordResetTokenService.setPasswordUrl(token.getToken());
		SshRecoveryEmailService.RecoveryEmailOutcome outcome =
				sshRecoveryEmailService.sendRecoveryLink(student, url);

		operation.markCompleted(result);
		String suffix = outcome == SshRecoveryEmailService.RecoveryEmailOutcome.SENT
				? "" : " (no email)";
		auditService.record(operation.getApprovedBy(),
				"RECOVERED ssh-lockout " + login + suffix);
		log.info("recoverSshLockout: login={} recovered, emailOutcome={}", login, outcome);
	}
}
