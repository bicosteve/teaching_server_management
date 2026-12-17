package cz.fit.tsm.service.csv;

/**
 * One validated team-assignment row parsed from a team import CSV (F7).
 * {@code rowNumber} is the 1-based line number of the data row as it appeared in
 * the file (the header is not counted), used for the per-row error report.
 *
 * <p>Each team becomes one Linux group; {@code teamName} is the team label (its
 * slug legality is validated client-side, not here). Identity is keyed on
 * {@code admissionNumber}: a student may be assigned to exactly one team, so an
 * admission_number is de-duplicated across the whole file.
 */
public record ParsedTeamRow(int rowNumber, String teamName, String admissionNumber) {
}
