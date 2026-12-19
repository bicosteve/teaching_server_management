package cz.fit.tsm.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The minimum-roster policy for setting coursework in a course.
 *
 * <p>A teacher may not add an assignment (individual track) or a team project
 * (team track) to a course until it has at least {@link #MIN_ACTIVE_STUDENTS}
 * actively-enrolled students: a course with no — or a single — student is not a
 * class worth a teacher's time. The rule guards <em>creation</em> only; existing
 * coursework is never retroactively removed if a roster later drops below the
 * threshold.
 *
 * <p>Both services reuse this one helper so the threshold and the message can
 * never drift apart.
 */
final class CourseRoster {

	/** Fewest actively-enrolled students a course needs before it may take coursework. */
	static final int MIN_ACTIVE_STUDENTS = 2;

	private CourseRoster() {
	}

	/**
	 * @param activeStudentCount the course's current count of ACTIVE enrollments
	 * @throws ResponseStatusException 422 if the course has fewer than
	 *                                 {@link #MIN_ACTIVE_STUDENTS} active students
	 */
	static void requireMinimumActiveStudents(long activeStudentCount) {
		if (activeStudentCount < MIN_ACTIVE_STUDENTS) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
					"Register at least " + MIN_ACTIVE_STUDENTS
							+ " students before adding assignments or projects to this course.");
		}
	}
}
