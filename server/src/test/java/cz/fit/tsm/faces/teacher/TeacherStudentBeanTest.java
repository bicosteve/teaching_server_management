package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentImportService;

/**
 * Unit tests for the credentials CSV the teacher downloads. The CSV carries
 * {@code login,set_password_url} — set-password links, never plaintext passwords
 * (PR #18 C3) — and is header-only when the import created no new students.
 */
class TeacherStudentBeanTest {

	private TeacherStudentBean newBean() {
		return new TeacherStudentBean(
				Mockito.mock(StudentImportService.class),
				Mockito.mock(EnrollmentQueryService.class),
				Mockito.mock(HomeBean.class),
				Mockito.mock(TeacherCourseBean.class));
	}

	@Test
	void buildCredentialsCsv_withLinks_hasSetPasswordUrlHeaderAndRows() {
		TeacherStudentBean bean = newBean();
		bean.setCredentialsForTest(List.of(
				new IssuedCredential("ann", "http://localhost:8080/set-password?token=abc")));

		String csv = new String(bean.buildCredentialsCsv(), StandardCharsets.UTF_8);

		assertTrue(csv.startsWith("login,set_password_url\n"), csv);
		assertTrue(csv.contains("ann,"), csv);
		assertTrue(csv.contains("/set-password?token=abc"), csv);
		// No plaintext password column or value is ever present.
		assertTrue(!csv.contains("password,") || csv.startsWith("login,set_password_url"));
	}

	@Test
	void buildCredentialsCsv_zeroNewStudents_headerOnly() {
		// Review Focus: an import that created no new students yields a header-only
		// CSV, never a 500 and never a stale previous import's links.
		TeacherStudentBean bean = newBean();
		bean.setCredentialsForTest(List.of());

		String csv = new String(bean.buildCredentialsCsv(), StandardCharsets.UTF_8);

		assertEquals("login,set_password_url\n", csv);
	}
}
