package cz.fit.tsm.controller.teacher;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.StudentImportService;

/**
 * REST parallel surface for the student CSV import (the JSF UI is the primary
 * one). Accepts a multipart CSV and returns the import <em>result</em> — counts
 * and per-row outcomes. The generated credentials are deliberately not returned
 * here: they are a browser/session concern streamed by
 * {@link TeacherCredentialsDownloadController}, so no plaintext password ever
 * leaves through this API.
 */
@RestController
@RequestMapping("/api/teacher/courses/{courseId}/students")
public class TeacherStudentController {

	private static final Logger log = LoggerFactory.getLogger(TeacherStudentController.class);

	private final StudentImportService studentImportService;

	public TeacherStudentController(StudentImportService studentImportService) {
		this.studentImportService = studentImportService;
	}

	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public StudentImportResultResponse importCsv(@AuthenticationPrincipal UserPrincipal principal,
			@PathVariable UUID courseId, @RequestParam("file") MultipartFile file) {
		log.info("importCsv: teacher={} course={} file={} bytes={}", principal != null ? principal.getId() : null,
				courseId, file.getOriginalFilename(), file.getSize());

		try (InputStream in = file.getInputStream()) {
			return studentImportService.requestImport(courseId, principal.getId(), in);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read uploaded CSV", ex);
		}
	}
}
