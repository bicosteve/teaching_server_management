package cz.fit.tsm.faces.student;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.StudentEnrollmentView;
import cz.fit.tsm.dto.StudentTeamView;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentTeamQuery;
import cz.fit.tsm.service.StudentTeamService;

/**
 * The student's "My Team" page bean: resolves the current student fresh, filters
 * enrolments to ACTIVE, delegates team reads to the query service for the
 * selected course, and renders empty (never errors) when no one is logged in or
 * no course is selected. Mutating actions no-op without a user, so they never
 * touch the service in that case.
 */
class StudentTeamBeanTest {

    private final HomeBean homeBean = mock(HomeBean.class);
    private final EnrollmentQueryService enrollmentQueryService = mock(EnrollmentQueryService.class);
    private final StudentTeamQuery studentTeamQuery = mock(StudentTeamQuery.class);
    private final StudentTeamService studentTeamService = mock(StudentTeamService.class);
    private final ProjectRepository projectRepository = mock(ProjectRepository.class);

    private final StudentTeamBean bean = new StudentTeamBean(homeBean, enrollmentQueryService,
            studentTeamQuery, studentTeamService, projectRepository);

    private static final UUID STUDENT_ID = UUID.randomUUID();
    private static final UUID COURSE_ACTIVE = UUID.randomUUID();
    private static final UUID COURSE_DROPPED = UUID.randomUUID();

    private static UserResponse student() {
        return new UserResponse(STUDENT_ID, "S", "S", "s@x.com", "s",
                UserRole.STUDENT, UserStatus.ACTIVE, null);
    }

    private static StudentEnrollmentView enrolment(UUID courseId, String name, EnrollmentStatus status) {
        return new StudentEnrollmentView(courseId, name, status, Instant.now());
    }

    @Test
    void getMyActiveCourses_keepsOnlyActiveEnrolments() {
        when(homeBean.getCurrentUser()).thenReturn(student());
        when(enrollmentQueryService.listMyEnrollments(STUDENT_ID)).thenReturn(List.of(
                enrolment(COURSE_ACTIVE, "Algorithms I", EnrollmentStatus.ACTIVE),
                enrolment(COURSE_DROPPED, "Dropped", EnrollmentStatus.WITHDRAWN),
                enrolment(UUID.randomUUID(), "Done", EnrollmentStatus.COMPLETED)));

        assertThat(bean.getMyActiveCourses())
                .extracting(StudentEnrollmentView::courseId)
                .containsExactly(COURSE_ACTIVE);
        assertThat(bean.isHasActiveCourses()).isTrue();
    }

    @Test
    void getMyActiveCourses_noUser_returnsEmpty() {
        when(homeBean.getCurrentUser()).thenReturn(null);

        assertThat(bean.getMyActiveCourses()).isEmpty();
        assertThat(bean.isHasActiveCourses()).isFalse();
    }

    @Test
    void selectCourse_setsCourseAndResetsFormSelections() {
        bean.setSelectedProjectId(UUID.randomUUID());
        bean.setSelectedMemberIds(List.of(UUID.randomUUID()));

        bean.selectCourse(COURSE_ACTIVE);

        assertThat(bean.getSelectedCourseId()).isEqualTo(COURSE_ACTIVE);
        assertThat(bean.isCourseSelected()).isTrue();
        assertThat(bean.getSelectedProjectId()).isNull();
        assertThat(bean.getSelectedMemberIds()).isEmpty();
    }

    @Test
    void getMyTeam_delegatesToQueryForSelectedCourse() {
        StudentTeamView team = new StudentTeamView(UUID.randomUUID(), "s", STUDENT_ID,
                List.of(), StudentTeamView.Status.PENDING);
        when(homeBean.getCurrentUser()).thenReturn(student());
        when(studentTeamQuery.myTeam(STUDENT_ID, COURSE_ACTIVE)).thenReturn(Optional.of(team));
        bean.selectCourse(COURSE_ACTIVE);

        assertThat(bean.getMyTeam()).isSameAs(team);
        assertThat(bean.isHasTeam()).isTrue();
    }

    @Test
    void getMyTeam_noCourseSelected_returnsNull() {
        when(homeBean.getCurrentUser()).thenReturn(student());

        assertThat(bean.getMyTeam()).isNull();
        assertThat(bean.isHasTeam()).isFalse();
    }

    @Test
    void getCandidates_noCourseSelected_returnsEmpty() {
        when(homeBean.getCurrentUser()).thenReturn(student());

        assertThat(bean.getCandidates()).isEmpty();
    }

    @Test
    void register_noUser_noOpsService() {
        when(homeBean.getCurrentUser()).thenReturn(null);
        bean.setSelectedCourseId(COURSE_ACTIVE);

        bean.register();

        verifyNoInteractions(studentTeamService);
    }
}
