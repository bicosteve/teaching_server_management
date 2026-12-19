package cz.fit.tsm.validation;

import java.util.regex.Pattern;

/**
 * Shared validation of a Linux student login (username).
 *
 * <p>The grammar — {@code ^[a-z_][a-z0-9_-]{0,31}$} — mirrors the useradd
 * username constraints: it must start with a lowercase letter or underscore and
 * contain only lowercase letters, digits, underscores and hyphens, up to 32
 * characters. This is the single source of truth: {@code StudentCsvParser} (CSV
 * import) and the F18 SSH-recovery lockout-report endpoint both validate through
 * here, so a login that fails is never turned into a shell argv or an API payload
 * (N3 injection gate).
 */
public final class StudentLogin {

    public static final Pattern PATTERN = Pattern.compile("^[a-z_][a-z0-9_-]{0,31}$");

    private StudentLogin() {
    }

    /** True iff {@code login} is non-null and a valid Linux student login. */
    public static boolean matches(String login) {
        return login != null && PATTERN.matcher(login).matches();
    }
}
