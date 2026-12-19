package cz.fit.tsm.faces.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * The UI shows timestamps as day-month-year hour:minute (no seconds, no zone
 * text), in the zone where the application runs.
 */
class DateTimeDisplayTest {

	@Test
	void formatsAsDayMonthYearHourMinute_inGivenZone() {
		// 2026-12-19T09:45:30Z == 10:45 in Europe/Prague (UTC+1 in December).
		Instant instant = Instant.parse("2026-12-19T09:45:30Z");
		String out = DateTimeDisplay.format(instant, ZoneId.of("Europe/Prague"), Locale.ENGLISH);
		assertEquals("19 Dec 2026, 10:45", out);
	}

	@Test
	void dropsSeconds() {
		Instant instant = Instant.parse("2026-01-02T23:59:59Z");
		String out = DateTimeDisplay.format(instant, ZoneId.of("UTC"), Locale.ENGLISH);
		assertEquals("02 Jan 2026, 23:59", out);
		assertTrue(!out.contains(":59:"), "must not include seconds");
	}

	@Test
	void nullInstantRendersEmpty() {
		assertEquals("", DateTimeDisplay.format(null, ZoneId.of("UTC"), Locale.ENGLISH));
	}
}
