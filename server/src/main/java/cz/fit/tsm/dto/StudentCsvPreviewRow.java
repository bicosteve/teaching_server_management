package cz.fit.tsm.dto;

/**
 * One row in a dry-run CSV preview. For a valid row the cells are populated and
 * {@code malformed=false, messageKey=null}. For a malformed row the parser has
 * discarded the raw cells, so they are blank/null and the row carries only its
 * 1-based {@code rowNumber}, {@code malformed=true}, and the i18n {@code messageKey}
 * explaining why it will be rejected at import time.
 */
public record StudentCsvPreviewRow(int rowNumber, String firstName, String lastName,
		String admissionNumber, String email, String login, String sinceWhen,
		boolean malformed, String messageKey) {
}
