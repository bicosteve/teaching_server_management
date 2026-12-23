package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.StudentProvisioningPayload.Target;

/**
 * Resolves a {@code PROVISION_STUDENTS} operation's live provisioning block and
 * eligibility snapshot from its fixed identity targets.
 *
 * <p>Only the operation's original targets are ever considered; unrelated
 * current students are never added. The snapshot is taken at poll/feedback
 * time and is not a distributed lease: roster, account or namespace changes
 * after polling are not atomic with external Linux commands.
 */
@Component
public class StudentProvisioningView {

	public record Snapshot(UUID courseId, String courseName, String academicYear,
			List<Target> requested,
			List<Target> eligible,
			Map<String, String> excludedReasons,
			String blockedReason) {

		public boolean blocked() {
			return blockedReason != null;
		}

		public boolean noWork() {
			return blockedReason == null && eligible.isEmpty();
		}
	}

	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final CourseMutationGuard courseMutationGuard;

	public StudentProvisioningView(CourseRepository courseRepository, UserRepository userRepository,
			EnrollmentRepository enrollmentRepository, CourseMutationGuard courseMutationGuard) {
		this.courseRepository = courseRepository;
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.courseMutationGuard = courseMutationGuard;
	}

	public Snapshot resolve(UUID courseId, Map<String, Object> payload) {
		Course course = courseId == null ? null : courseRepository.findById(courseId).orElse(null);
		if (course == null) {
			return new Snapshot(courseId, null, null, List.of(), List.of(), Map.of(), "course_not_found");
		}
		String courseName = course.getName();
		String academicYear = course.getAcademicYear();
		if (course.isArchived()) {
			return new Snapshot(courseId, courseName, academicYear, List.of(), List.of(), Map.of(), "course_archived");
		}
		if (courseMutationGuard.hasInFlightArchiveOp(courseId)) {
			return new Snapshot(courseId, courseName, academicYear, List.of(), List.of(), Map.of(),
					"course_archive_in_flight");
		}
		List<Target> requested;
		try {
			requested = StudentProvisioningPayload.decode(payload);
		}
		catch (IllegalArgumentException ex) {
			return new Snapshot(courseId, courseName, academicYear, List.of(), List.of(), Map.of(),
					"invalid_target_configuration");
		}
		List<Target> eligible = new ArrayList<>();
		Map<String, String> excluded = new LinkedHashMap<>();
		for (Target target : requested) {
			String reason = exclusionReason(courseId, target);
			if (reason == null) {
				eligible.add(target);
			}
			else {
				excluded.put(target.login(), reason);
			}
		}
		return new Snapshot(courseId, courseName, academicYear, List.copyOf(requested), List.copyOf(eligible),
				Map.copyOf(excluded), null);
	}

	public Map<String, Object> build(UUID courseId, Map<String, Object> payload) {
		Snapshot snapshot = resolve(courseId, payload);
		Map<String, Object> block = new LinkedHashMap<>();
		block.put("name", snapshot.courseName());
		block.put("academic_year", snapshot.academicYear());
		List<Map<String, Object>> students = new ArrayList<>();
		for (Target target : snapshot.eligible()) {
			students.add(Map.of("login", target.login()));
		}
		block.put("students", students);
		block.put("no_work", snapshot.noWork());
		if (snapshot.blockedReason() != null) {
			block.put("blocked_reason", snapshot.blockedReason());
		}
		return block;
	}

	private String exclusionReason(UUID courseId, Target target) {
		User user = userRepository.findById(target.studentId()).orElse(null);
		if (user == null) {
			return "missing_student";
		}
		if (user.getRole() != UserRole.STUDENT) {
			return "not_student";
		}
		if (user.getStatus() != UserStatus.ACTIVE) {
			return "inactive_student";
		}
		if (!target.login().equals(user.getUsername())) {
			return "renamed_login";
		}
		Optional<Enrollment> enrollment = enrollmentRepository.findByCourseIdAndStudentId(courseId, target.studentId());
		if (enrollment.isEmpty() || enrollment.get().getStatus() != EnrollmentStatus.ACTIVE) {
			return "not_enrolled_active";
		}
		return null;
	}
}
