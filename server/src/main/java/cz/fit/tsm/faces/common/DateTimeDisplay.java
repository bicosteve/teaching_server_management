package cz.fit.tsm.faces.common;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Formats timestamps for display as day-month-year hour:minute (for example
 * {@code 19 Dec 2026, 10:45}) — no seconds and no timezone text — in the zone
 * where the application runs ({@link ZoneId#systemDefault()}).
 *
 * <p>All UI timestamp render sites go through here so the format is consistent
 * and defined in one place.
 */
public final class DateTimeDisplay {

	/** The single display pattern: day, short-month, year, 24h hour:minute. */
	private static final String PATTERN = "dd MMM yyyy, HH:mm";

	private DateTimeDisplay() {
	}

	/**
	 * Formats an instant in the application's local zone. Returns the empty
	 * string for {@code null} so empty cells render cleanly.
	 */
	public static String format(Instant instant) {
		return format(instant, ZoneId.systemDefault(), Locale.ENGLISH);
	}

	/** Overload for tests: explicit zone and locale. */
	public static String format(Instant instant, ZoneId zone, Locale locale) {
		if (instant == null) {
			return "";
		}
		return DateTimeFormatter.ofPattern(PATTERN, locale)
				.withZone(zone)
				.format(instant);
	}
}
