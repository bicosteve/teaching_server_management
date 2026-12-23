package cz.fit.tsm.faces.teacher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.primefaces.event.FileUploadEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.EmailSendLogView;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.StudentProvisioningService;
import cz.fit.tsm.service.csv.CsvFormatException;
import jakarta.inject.Named;

/**
 * Backs the teacher's "Manage Students" view: accepts a CSV upload, validates
 * the rows for preview (creating no users), and lets the teacher immediately
 * register the previewed rows for the selected course. Immediate registration
 * commits web users/enrolments and credentials together with a separate PENDING
 * Linux provisioning operation; credential emails are scheduled after commit.
 * Holds the upload preview plus the set-password links from the most recent
 * credential-bearing registration attempt so the teacher can download them
 * (re-downloadable for the session). The download carries
 * {@code login,set_password_url} links, never plaintext passwords (PR #18 C3).
 * Also exposes a separate provisioning-only recovery action for the selected
 * course's current active roster; it never uploads CSV, changes enrollment or
 * issues credentials.
 */
@Named
@Component
@SessionScope
public class TeacherStudentBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(TeacherStudentBean.class);

	private final StudentImportService studentImportService;
	private final EnrollmentQueryService enrollmentQueryService;
	private final HomeBean homeBean;
	private final TeacherCourseBean courseBean;
	private final StudentAccountDeletionService studentAccountDeletionService;
	private final StudentCsvPreviewService previewService;
	private final EmailSendLogRepository emailSendLogRepository;
	private final StudentProvisioningService studentProvisioningService;

	private StudentImportResultResponse result;
	private List<StudentCsvPreviewRow> preview;
	/**
	 * Item 4: the raw CSV bytes behind the current preview, kept so a later
	 * {@link #register()} commits the SAME file the teacher previewed. Cleared on
	 * register, cancel, or a fresh preview.
	 */
	private byte[] pendingCsv;

	public TeacherStudentBean(StudentImportService studentImportService,
			EnrollmentQueryService enrollmentQueryService, HomeBean homeBean,
			@Lazy TeacherCourseBean courseBean,
			StudentAccountDeletionService studentAccountDeletionService,
			StudentCsvPreviewService previewService,
			EmailSendLogRepository emailSendLogRepository,
			StudentProvisioningService studentProvisioningService) {
		this.studentImportService = studentImportService;
		this.enrollmentQueryService = enrollmentQueryService;
		this.homeBean = homeBean;
		this.courseBean = courseBean;
		this.studentAccountDeletionService = studentAccountDeletionService;
		this.previewService = previewService;
		this.emailSendLogRepository = emailSendLogRepository;
		this.studentProvisioningService = studentProvisioningService;
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void handlePreviewUpload(FileUploadEvent event) {
		// Item 4: parse for preview AND stash the raw bytes so a later register()
		// commits the SAME file the teacher previewed. Nothing is committed here
		// (no requestImport, no operation). Reset first.
		this.preview = null;
		this.pendingCsv = null;
		byte[] bytes;
		try (InputStream in = event.getFile().getInputStream()) {
			bytes = in.readAllBytes();
		}
		catch (IOException ex) {
			Messages.errorKey("f1.import.failed");
			return;
		}
		try {
			this.preview = previewService.preview(new java.io.ByteArrayInputStream(bytes));
			// Keep the bytes only once the preview parsed cleanly.
			this.pendingCsv = bytes;
			Messages.info(Messages.get("f1.import.dryRunDone"));
		}
		catch (CsvFormatException ex) {
			Messages.errorKey("f1.import.badHeader");
		}
		catch (RuntimeException ex) {
			// includes UncheckedIOException when the CSV reader fails mid-stream
			Messages.errorKey("f1.import.unreadable");
		}
	}

	/**
	 * Item 4: commits the previewed CSV. Immediately registers the SAME file
	 * bytes the teacher previewed (web enrolment plus a separate queued Linux
	 * provisioning operation) and clears the preview so the screen returns to
	 * its idle state. Does nothing when there is no active preview.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void register() {
		if (pendingCsv == null) {
			return;
		}
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("f1.import.noCourse");
			return;
		}
		this.result = null;
		try (InputStream in = new java.io.ByteArrayInputStream(pendingCsv)) {
			// Teacher owns registration: enrol immediately (no admin approval).
			// enrollNow records the COMPLETED web audit/credential op, queues
			// separate Linux provisioning, and schedules credential emails after
			// commit — so the bean needs no email wiring.
			StudentImportResultResponse response = studentImportService.enrollNow(course.id(), user.id(), in).response();
			this.result = response;
			Messages.info(Messages.get(response.provisioningOperationId() != null
					? "f1.import.enrolledProvisioningQueued"
					: "f1.import.enrolledWithoutProvisioning"));
			clearPreview();
		}
		catch (CsvFormatException ex) {
			Messages.errorKey("f1.import.badHeader");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("f1.import.failed"));
		}
		catch (IOException ex) {
			Messages.errorKey("f1.import.failed");
		}
		// Any other failure (e.g. the live diff or payload decode throwing) rolls back
		// the enrollment transaction; show a localized error instead of a raw 500 page.
		catch (RuntimeException ex) {
			log.error("register: immediate enroll failed course={}", course.id(), ex);
			Messages.errorKey("f1.import.failed");
		}
	}

	/**
	 * Requests Linux provisioning for the selected course's currently ACTIVE
	 * student roster via {@link StudentProvisioningService}. This is OS-only
	 * recovery: it never uploads CSV, changes enrollment, issues credentials or
	 * sends credential email. Service validation errors (empty roster, in-flight
	 * duplicate, archived course) are surfaced through the existing JSF
	 * message handling.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void requestProvisioning() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("f1.provision.noCourse");
			return;
		}
		try {
			studentProvisioningService.requestRecovery(course.id(), user.id());
			Messages.infoKey("f1.provision.requested");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("f1.provision.failed"));
		}
		catch (RuntimeException ex) {
			log.error("requestProvisioning: recovery request failed course={}", course.id(), ex);
			Messages.errorKey("f1.provision.failed");
		}
	}

	/**
	 * Item 4: discards the current preview without committing anything, returning
	 * the screen to its idle state.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void cancelPreview() {
		clearPreview();
	}

	/** Clears the preview rows and the stashed CSV bytes. */
	private void clearPreview() {
		this.preview = null;
		this.pendingCsv = null;
	}

	public List<StudentCsvPreviewRow> getPreview() {
		return preview;
	}

	public boolean isHasPreview() {
		return preview != null && !preview.isEmpty();
	}

	public StudentImportResultResponse getResult() {
		return result;
	}

	/**
	 * The current enrolled roster for the selected course (PR #18 C2), loaded
	 * fresh from the database on each render so it never depends on a transient
	 * import summary. Empty when no course is selected.
	 */
	public List<RosterEntry> getEnrolledStudents() {
		CourseResponse course = courseBean.getSelectedCourse();
		if (course == null) {
			return List.of();
		}
		return enrollmentQueryService.listEnrolledReadable(homeBean.getCurrentPrincipal(), course.id());
	}

	public boolean isHasResult() {
		return result != null;
	}

	public boolean isReadOnly() {
		UserResponse u = homeBean.getCurrentUser();
		return u != null && u.role() == UserRole.TA;
	}

	/** Localised one-line summary of the import counts for the view. */
	public String getSummary() {
		if (result == null) {
			return "";
		}
		// Register now enrols immediately, so the summary reports the REAL outcome
		// (created / updated / already-enrolled / errors), not a pending preview.
		return Messages.get("f1.import.summaryCounts")
				.replace("{0}", Integer.toString(result.created()))
				.replace("{1}", Integer.toString(result.updated()))
				.replace("{2}", Integer.toString(result.alreadyEnrolled()))
				.replace("{3}", Integer.toString(result.errors()));
	}

	public boolean isHasCredentials() {
		return !currentCredentials().isEmpty();
	}

	/**
	 * The set-password links for the selected course's latest credential-bearing
	 * registration attempt, resolved on demand (never stashed), so the teacher
	 * sees the current committed batch — not a stale one — and the download works
	 * in a later session. Empty when no course is selected or nothing issued
	 * credentials.
	 */
	private List<IssuedCredential> currentCredentials() {
		if (credentialsResolverForTest != null) {
			return credentialsResolverForTest;
		}
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			return List.of();
		}
		return studentImportService.credentialsFor(course.id(), user.id());
	}

	/** Test seam: forces {@link #currentCredentials()} to return a fixed list. */
	private List<IssuedCredential> credentialsResolverForTest;

	void setCredentialsForTest(List<IssuedCredential> credentials) {
		this.credentialsResolverForTest = List.copyOf(credentials);
	}

	/**
	 * Builds the credentials CSV ({@code login,set_password_url}) on demand from
	 * the held list — set-password links, never passwords (PR #18 C3). With no new
	 * students the CSV is header-only (no error). Rebuilt each call so the download
	 * works repeatedly within the session. Streamed to the teacher by
	 * {@link cz.fit.tsm.controller.teacher.TeacherCredentialsDownloadController}
	 * (a dedicated GET endpoint) rather than JSF {@code p:fileDownload}, which is
	 * unreliable inside the AJAX-updated fragment.
	 */
	public byte[] buildCredentialsCsv() {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
			writer.write("login,set_password_url\n");
			for (IssuedCredential credential : currentCredentials()) {
				writer.write(csvField(credential.login()));
				writer.write(",");
				writer.write(csvField(credential.setPasswordUrl()));
				writer.write("\n");
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to build credentials CSV", ex);
		}
		return out.toByteArray();
	}

	/** Minimal CSV quoting: wrap in quotes and double embedded quotes if needed. */
	private static String csvField(String value) {
		if (value == null) {
			return "";
		}
		if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
			return "\"" + value.replace("\"", "\"\"") + "\"";
		}
		return value;
	}

	/**
	 * The import diff from the most recent CSV upload preview, or null if
	 * no upload has been made in this session.
	 */
	public StudentImportDiff getImportDiff() {
		return result != null ? result.diff() : null;
	}
	
	/**
	 * The enrolled students who are currently marked for removal (derived from
	 * the live roster - no separate query).
	 */
	public List<RosterEntry> getMarkedStudents() {
		return getEnrolledStudents().stream()
			.filter(s -> s.accountStatus() == UserStatus.MARKED_FOR_REMOVAL)
			.toList();
	}
	
	/**
	 * Whether any enrolled students are currently marked for removal.
	 */
	public boolean isHasMarkedStudents() {
		return !getMarkedStudents().isEmpty();
	}
	
	/**
	 * Confirms deletion of all currently marked students by delegating to
	 * the StudentAccountDeletionService. Requires the teacher to have
	 * selected a course.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void confirmDeletion() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("f5.delete.noCourse");
			return;
		}
		List<String> markedLogins = getMarkedStudents().stream()
			.map(RosterEntry::username)
			.toList();
		try {
			studentAccountDeletionService.requestDeletion(course.id(), user.id(), markedLogins);
			Messages.info(Messages.get("f5.delete.requested"));
		} catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("f5.delete.requested"));
		}
	}
	/**
	 * The F6 send-status window rows for the teacher's latest credential-bearing
	 * registration attempt: each student's email and whether their
	 * set-password-link email was SENT or FAILED.
	 * Resolved from the DB (not request state) so it survives a page reload. Empty when
	 * there is no completed batch or no current user/course.
	 */
	public List<EmailSendLogView> getEmailLog() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			return List.of();
		}
		return studentImportService.latestCredentialImportOperationId(course.id(), user.id())
				.map(opId -> emailSendLogRepository.findByOperationIdOrderBySentAtAsc(opId).stream()
						.map(r -> new EmailSendLogView(r.getEmail(), r.getStatus(), r.getError()))
						.toList())
				.orElse(List.of());
	}

	public boolean isHasEmailLog() {
		return !getEmailLog().isEmpty();
	}
}
