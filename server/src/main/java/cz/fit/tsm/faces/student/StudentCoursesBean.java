package cz.fit.tsm.faces.student;

import java.io.Serializable;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;

import cz.fit.tsm.dto.StudentEnrollmentView;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.service.EnrollmentQueryService;
import jakarta.inject.Named;

/**
 * Backs the student's own registration-status page: lists every course the
 * logged-in student is (or was) enrolled in, with the per-course enrollment
 * status. Read-only — the student can see their status but cannot self-enroll
 * or self-withdraw. Loaded fresh on each render so it always reflects the
 * current roster. Renders an empty state (never an error) when the student has
 * no enrollments or no one is logged in.
 */
@Named
@Component
@SessionScope
public class StudentCoursesBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private final EnrollmentQueryService enrollmentQueryService;
	private final HomeBean homeBean;

	public StudentCoursesBean(EnrollmentQueryService enrollmentQueryService, HomeBean homeBean) {
		this.enrollmentQueryService = enrollmentQueryService;
		this.homeBean = homeBean;
	}

	/**
	 * The current student's courses with per-course status, or an empty list when
	 * no one is logged in. Resolved on demand (never stashed) so it reflects the
	 * live roster — including a course the student was just withdrawn from.
	 */
	public List<StudentEnrollmentView> getMyEnrollments() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null) {
			return List.of();
		}
		return enrollmentQueryService.listMyEnrollments(user.id());
	}

	public boolean isHasEnrollments() {
		return !getMyEnrollments().isEmpty();
	}
}
