package cz.fit.tsm.dto;

import java.util.List;

/**
 * Classification of a parsed CSV against a course's current roster.
 *
 * <p>Each bucket holds {@code login} strings (the CSV-side login for
 * added/changed/unchanged, the roster-side username for removed).
 * Lists are returned in deterministic order.
 */
public record StudentImportDiff(
        List<String> added,
        List<String> removed,
        List<String> changed,
        List<String> unchanged) {

    public int addedCount() {
        return added.size();
    }

    public int removedCount() {
        return removed.size();
    }

    public int changedCount() {
        return changed.size();
    }

    public int unchangedCount() {
        return unchanged.size();
    }
}
