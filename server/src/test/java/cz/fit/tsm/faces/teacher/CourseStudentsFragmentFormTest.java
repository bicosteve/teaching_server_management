package cz.fit.tsm.faces.teacher;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * The teacher "manage students" fragment is included inside the {@code appShell}
 * {@code <h:form>} (see templates/shell.xhtml). A fragment that declares its own
 * {@code <h:form>} therefore produces a NESTED form, which is invalid HTML — the
 * browser drops the inner form and any command button inside it submits nothing.
 *
 * <p>That is exactly why the Register / Cancel buttons did nothing. This test
 * guards against reintroducing a nested form in this fragment: it must contain
 * no {@code <h:form} at all and rely on the ambient appShell form (just like the
 * working delete button does).
 */
class CourseStudentsFragmentFormTest {

	private static final Path FRAGMENT = Path.of(
			"src/main/resources/META-INF/resources/teacher/fragments/course-students.xhtml");

	@Test
	void registerCancelButtonsAreNotWrappedInTheirOwnForm() throws Exception {
		String xhtml = Files.readString(FRAGMENT);
		// The only legitimate <h:form> here is the file-upload dialog (multipart,
		// submitted by p:fileUpload's own mechanism, which tolerates nesting).
		// A dedicated register/cancel form was the bug: being nested in appShell it
		// is dropped by the browser and its p:commandButtons submit nothing.
		assertThat(xhtml)
				.as("Register/Cancel must rely on the ambient appShell form, not a nested one")
				.doesNotContain("studentRegisterForm");
	}

	@Test
	void fragmentHasAtMostOneForm() throws Exception {
		String xhtml = Files.readString(FRAGMENT);
		int forms = xhtml.split("<h:form", -1).length - 1;
		assertThat(forms)
				.as("only the file-upload dialog may declare a form; everything else uses appShell")
				.isLessThanOrEqualTo(1);
	}

	@Test
	void provisioningRecoveryButtonIsTeacherOnlyAndUsesAmbientForm() throws Exception {
		String xhtml = Files.readString(FRAGMENT);
		int button = xhtml.indexOf("action=\"#{teacherStudentBean.requestProvisioning}\"");
		int uploadFormEnd = xhtml.indexOf("</h:form>");

		assertThat(button).as("provisioning recovery button must exist").isGreaterThan(-1);
		assertThat(uploadFormEnd).isGreaterThan(-1);
		assertThat(button)
				.as("recovery button must be outside the upload dialog form and use appShell")
				.isGreaterThan(uploadFormEnd);
		assertThat(xhtml).contains("value=\"#{msg['f1.provision.request']}\"");
		assertThat(xhtml).contains("action=\"#{teacherStudentBean.requestProvisioning}\"");
		assertThat(xhtml).contains("rendered=\"#{not teacherStudentBean.readOnly}\"");
		assertThat(xhtml.split("<h:form", -1).length - 1)
				.as("adding recovery must not introduce a nested form")
				.isLessThanOrEqualTo(1);
	}
}
