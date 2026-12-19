package cz.fit.tsm.faces.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import cz.fit.tsm.dto.LoginRequest;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.service.AuthService;

import jakarta.faces.application.Application;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;

/**
 * Item 5: the login role picker is validated. When the role a user selects does
 * not match their account's real role, login is rejected and no navigation
 * happens — regardless of correct credentials.
 */
class LoginBeanRoleTest {

	private final AuthService authService = mock(AuthService.class);

	private User studentUser() {
		return new User("S", "T", "s@x.com", "hash", UserRole.STUDENT, "s", UserStatus.ACTIVE);
	}

	private void runWithFaces(Runnable body) {
		FacesContext ctx = mock(FacesContext.class);
		Application app = mock(Application.class);
		ExternalContext ext = mock(ExternalContext.class);
		java.util.ResourceBundle bundle = mock(java.util.ResourceBundle.class);
		when(ctx.getApplication()).thenReturn(app);
		when(ctx.getExternalContext()).thenReturn(ext);
		when(app.getResourceBundle(ctx, "msg")).thenReturn(bundle);
		when(bundle.getString(anyString())).thenReturn("This account is not a teacher");
		try (MockedStatic<FacesContext> mocked = Mockito.mockStatic(FacesContext.class)) {
			mocked.when(FacesContext::getCurrentInstance).thenReturn(ctx);
			body.run();
		}
	}

	@Test
	void mismatchedRolePick_isRejected_andDoesNotAuthenticate() {
		when(authService.authenticate(any(LoginRequest.class))).thenReturn(studentUser());

		LoginBean bean = new LoginBean(authService);
		bean.setUsernameOrEmail("s");
		bean.setPassword("password");
		// The student account picks TEACHER — a mismatch.
		bean.setSelectedRole(LoginRolePick.TEACHER);

		final String[] outcome = new String[1];
		runWithFaces(() -> outcome[0] = bean.login());

		// Rejected: no navigation outcome (stays on login).
		assertThat(outcome[0]).isNull();
	}
}
