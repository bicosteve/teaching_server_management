package cz.fit.tsm.faces.student;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.StudentEnrollmentView;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.service.EnrollmentQueryService;

/**
 * The student's own registration-status page: delegates to
 * {@link EnrollmentQueryService#listMyEnrollments} for the current student, and
 * renders an empty state when there is no current user.
 */
class StudentCoursesBeanTest {

	private final EnrollmentQueryService queryService = mock(EnrollmentQueryService.class);
	private final HomeBean homeBean = mock(HomeBean.class);
	private final StudentCoursesBean bean = new StudentCoursesBean(queryService, homeBean);

	private static final UUID STUDENT_ID = UUID.randomUUID();

	private static UserResponse student() {
		return new UserResponse(STUDENT_ID, "S", "S", "s@x.com", "s",
				UserRole.STUDENT, UserStatus.ACTIVE, null);
	}

	@Test
	void getMyEnrollments_delegatesToQueryServiceForCurrentStudent() {
		StudentEnrollmentView view = new StudentEnrollmentView(
				UUID.randomUUID(), "Algorithms I", EnrollmentStatus.ACTIVE, Instant.now());
		when(homeBean.getCurrentUser()).thenReturn(student());
		when(queryService.listMyEnrollments(STUDENT_ID)).thenReturn(List.of(view));

		assertThat(bean.getMyEnrollments()).containsExactly(view);
		assertThat(bean.isHasEnrollments()).isTrue();
	}

	@Test
	void getMyEnrollments_noUser_returnsEmpty() {
		when(homeBean.getCurrentUser()).thenReturn(null);

		assertThat(bean.getMyEnrollments()).isEmpty();
		assertThat(bean.isHasEnrollments()).isFalse();
	}
}
