package cz.fit.tsm.service;

import java.util.Locale;

/**
 * Existing operations-client naming rules, pinned by shared JSON vectors.
 * Keep in sync with client/operations/handlers/groups.py; no namespace migration.
 */
public final class LinuxGroupNames {
    private static final int MAX_LENGTH = 32;
    private static final String PREFIX = "c-";

    private LinuxGroupNames() { }

    public static String course(String name, String year) {
        String suffix = "-" + slug(year);
        return checked(PREFIX + budgeted(slug(name), MAX_LENGTH - PREFIX.length() - suffix.length()) + suffix);
    }

    public static String team(String course, String year, String team) {
        // Academic year is intentionally absent in the legacy team-group shape.
        String suffix = "-" + slug(team);
        return checked(PREFIX + budgeted(slug(course), MAX_LENGTH - PREFIX.length() - suffix.length()) + suffix);
    }

    private static String slug(String value) {
        if (value == null) throw new IllegalArgumentException("Missing group label");
        String slug = value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) throw new IllegalArgumentException("Empty group slug");
        return slug;
    }

    private static String budgeted(String value, int budget) {
        if (budget < 1) throw new IllegalArgumentException("Group suffix too long");
        String result = value.substring(0, Math.min(value.length(), budget)).replaceAll("-+$", "");
        if (result.isEmpty()) throw new IllegalArgumentException("Empty group prefix");
        return result;
    }

    private static String checked(String name) {
        if (!name.matches("[a-z_][a-z0-9_-]{0,31}")) throw new IllegalArgumentException("Invalid group name");
        return name;
    }
}
