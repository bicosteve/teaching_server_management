package cz.fit.tsm.controller.teacher;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.DeleteStudentsRequest;
import cz.fit.tsm.dto.DeleteStudentsResponse;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentProvisioningResponse;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.StudentProvisioningPayload;
import cz.fit.tsm.service.StudentProvisioningService;

/**
 * REST parallel surface for the student CSV import (the JSF UI is the primary
 * one). Accepts a multipart CSV and <em>enrols every valid row immediately</em>
 * (teacher owns registration — no admin approval), returning the web import
 * result: counts, per-row outcomes and the optional queued Linux provisioning
 * operation id. This mirrors the JSF Register action
 * ({@code TeacherStudentBean.register} -> {@code enrollNow}) so both surfaces
 * have the same semantics: web enrollment and a separate PENDING
 * {@code PROVISION_STUDENTS} operation commit together, and credential emails
 * are scheduled only after commit. The generated credentials are deliberately
 * not returned here: they are a browser/session concern streamed by
 * {@link TeacherCredentialsDownloadController}, so no plaintext password ever
 * leaves through this API. A separate provisioning-only recovery endpoint
 * queues OS work for the current active roster without uploading CSV, changing
 * enrollment or issuing credentials.
 */
@RestController
@RequestMapping("/api/teacher/courses/{courseId}/students")
public class TeacherStudentController {

	private static final Logger log = LoggerFactory.getLogger(TeacherStudentController.class);

	private final StudentImportService studentImportService;
	private final StudentAccountDeletionService studentAccountDeletionService;
	private final StudentProvisioningService studentProvisioningService;

	public TeacherStudentController(StudentImportService studentImportService,
		StudentAccountDeletionService studentAccountDeletionService,
		StudentProvisioningService studentProvisioningService) {
		this.studentImportService = studentImportService;
		this.studentAccountDeletionService = studentAccountDeletionService;
		this.studentProvisioningService = studentProvisioningService;
	}

	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public StudentImportResultResponse importCsv(@AuthenticationPrincipal UserPrincipal principal,
			@PathVariable UUID courseId, @RequestParam("file") MultipartFile file) {
		log.info("importCsv: teacher={} course={} file={} bytes={}", principal != null ? principal.getId() : null,
				courseId, file.getOriginalFilename(), file.getSize());

		try (InputStream in = file.getInputStream()) {
			// Immediate enroll (same as the JSF Register action). Return only the
			// result response; credentials never leave through this API.
			return studentImportService.enrollNow(courseId, principal.getId(), in).response();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read uploaded CSV", ex);
		}
	}

	/**
	 * Queues a fresh OS-only provisioning recovery request for the course's
	 * current ACTIVE student roster. Never uploads CSV, issues credentials or
	 * modifies web enrollment; service ownership, archive and in-flight guards
	 * are preserved as HTTP errors.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/provision")
	public StudentProvisioningResponse requestProvisioning(@AuthenticationPrincipal UserPrincipal principal,
			@PathVariable UUID courseId) {
		ServerOperation operation = studentProvisioningService.requestRecovery(courseId, principal.getId());
		int targetCount = StudentProvisioningPayload.decode(operation.getPayload()).size();
		return new StudentProvisioningResponse(operation.getId(), operation.getStatus(), targetCount);
	}

	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
	public DeleteStudentsResponse confirmDeletion(@AuthenticationPrincipal UserPrincipal principal,
		@PathVariable UUID courseId, @RequestBody DeleteStudentsRequest request) {
		if (request.logins() == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No logins provided");
		}
		ServerOperation op = studentAccountDeletionService.requestDeletion(courseId, principal.getId(),
			request.logins());
		return DeleteStudentsResponse.from(op, request.logins().size());
	}
}
