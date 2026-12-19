package cz.fit.tsm.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.security.UserPrincipal;

/**
* Read-only roster query backing the teacher's "Manage Students" view (PR #18
* C2): lists the students currently enrolled in a course, ordered by username,
* after verifying the caller owns the course. Loaded fresh on each render so the
* roster never depends on a transient import summary.
*/
@Service
public class EnrollmentQueryService {

	private final CourseRepository courseRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;
	private final AssistantScopeService assistantScopeService;

	public EnrollmentQueryService(CourseRepository courseRepository,
			EnrollmentRepository enrollmentRepository, UserRepository userRepository,
			AssistantScopeService assistantScopeService) {
		this.courseRepository = courseRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.userRepository = userRepository;
		this.assistantScopeService = assistantScopeService;
	}

	/**
	* The students currently enrolled in {@code courseId}, ordered by username.
	* Verifies the teacher owns the course (404 otherwise); returns an empty list
	* when the course has no enrolments.
	*/
	@Transactional(readOnly = true)
	public List<RosterEntry> listEnrolled(UUID courseId, UUID teacherId) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
		.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		return rosterOf(courseId);
	}

	/**
	* Role-aware roster query: returns the enrolled students for a course the
	* principal is allowed to read. For {@code TEACHER} this is the existing
	* owner-checked path; for {@code TA} it requires {@code canRead} before
	* fetching the roster; all other roles get an empty list. A null principal
	* or null role returns an empty list (the view renders an empty roster
	* cleanly rather than throwing an error page).
	*/
	@Transactional(readOnly = true)
	public List<RosterEntry> listEnrolledReadable(UserPrincipal principal, UUID courseId) {
		if (principal == null || principal.getRole() == null) {
			return List.of();
		}
		return switch (principal.getRole()) {
		case TEACHER -> listEnrolled(courseId, principal.getId());
		case TA -> {
			if (!assistantScopeService.canRead(principal, courseId)) {
				yield List.of();
			}
			yield rosterOf(courseId);
		}
		default -> List.of();
		};
	}

	/** Fetches and sorts the enrolled students for a course (no owner check). */
	private List<RosterEntry> rosterOf(UUID courseId) {
		// F17: each enrollment carries a per-course status. Build a student -> status
		// map, then join it onto the User records. WITHDRAWN students (left THIS
		// course) are omitted from the roster; ACTIVE and COMPLETED are shown with
		// their enrollment status so the roster tag reflects the per-course state.
		Map<UUID, EnrollmentStatus> statusByStudent = enrollmentRepository.findByCourseId(courseId).stream()
		.filter(e -> e.getStatus() != EnrollmentStatus.WITHDRAWN)
		.collect(Collectors.toMap(Enrollment::getStudentId, Enrollment::getStatus, (a, b) -> a));
		if (statusByStudent.isEmpty()) {
			return List.of();
		}
		return userRepository.findAllById(statusByStudent.keySet()).stream()
		.filter(user -> statusByStudent.containsKey(user.getId()))
		.map(user -> RosterEntry.of(user, statusByStudent.get(user.getId())))
		.sorted(Comparator.comparing(RosterEntry::username,
		Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
		.toList();
	}
}
