package cz.fit.tsm.faces.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

import cz.fit.tsm.service.PasswordResetTokenService;
import cz.fit.tsm.service.PasswordResetTokenService.ConsumeResult;

import jakarta.faces.context.FacesContext;
import jakarta.inject.Named;

/**
 * Backs the public {@code /set-password} page (PR #18 C3). A newly imported
 * student opens the set-password link (carrying a one-time token) and sets their
 * own password here — no plaintext password is ever shown to anyone.
 *
 * <p>Client-side validation (non-blank, min length, matching confirmation)
 * happens before the token is touched, so a validation slip does NOT consume the
 * token and the student can retry with the same link. An INVALID / EXPIRED /
 * USED token all surface the SAME generic error ({@code setPassword.tokenRejected})
 * to avoid token/user enumeration.
 */
@Named
@Component
@RequestScope
public class SetPasswordBean {

	private static final Logger log = LoggerFactory.getLogger(SetPasswordBean.class);
	private static final int MIN_LENGTH = 8;

	private final PasswordResetTokenService tokenService;

	private String token;
	private String password;
	private String confirmPassword;

	private boolean success;
	private String messageKey;

	public SetPasswordBean(PasswordResetTokenService tokenService) {
		this.tokenService = tokenService;
	}

	public void submit() {
		success = false;

		if (password == null || password.length() < MIN_LENGTH || !password.equals(confirmPassword)) {
			// Token is never consumed on a validation failure — the link stays valid.
			fail("setPassword.invalidInput");
			return;
		}

		ConsumeResult result = tokenService.consume(token, password);
		if (result == ConsumeResult.OK) {
			success = true;
			messageKey = "setPassword.success";
			addMessage(true, messageKey);
			log.info("submit: password set via set-password token");
			return;
		}
		// INVALID / EXPIRED / USED → one generic error (no enumeration).
		fail("setPassword.tokenRejected");
	}

	private void fail(String key) {
		messageKey = key;
		addMessage(false, key);
	}

	/** Pushes a Faces message only when a FacesContext exists (not in unit tests). */
	private void addMessage(boolean info, String key) {
		if (FacesContext.getCurrentInstance() == null) {
			return;
		}
		if (info) {
			Messages.infoKey(key);
		}
		else {
			Messages.errorKey(key);
		}
	}

	public String getToken() {
		return token;
	}

	public void setToken(String token) {
		this.token = token;
	}

	public String getPassword() {
		return password;
	}

	public void setPassword(String password) {
		this.password = password;
	}

	public String getConfirmPassword() {
		return confirmPassword;
	}

	public void setConfirmPassword(String confirmPassword) {
		this.confirmPassword = confirmPassword;
	}

	public boolean isSuccess() {
		return success;
	}

	public String getMessageKey() {
		return messageKey;
	}
}
