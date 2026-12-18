package cz.fit.tsm.controller.teacher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.faces.teacher.TeacherStudentBean;
import cz.fit.tsm.security.UserPrincipal;

/**
 * Streams the one-time generated student credentials CSV held in the teacher's
 * session ({@link TeacherStudentBean}) to the browser as a file download.
 *
 * <p>This replaces the JSF {@code p:fileDownload} that proved unreliable inside
 * the AJAX-updated "Manage Students" fragment (it returned the full HTML page
 * with no {@code Content-Disposition}; cf. PrimeFaces issue #9702). A plain
 * {@code GET} sidesteps JSF's download flow entirely, is re-downloadable for the
 * session, and is unit-testable.
 *
 * <p>Secured by the browser filter chain ({@code /teacher/**} requires
 * {@code ROLE_TEACHER}). Because the credentials live in the session-scoped bean
 * tied to this HTTP session, a teacher can only ever reach their own import's
 * credentials.
 */
@RestController
@RequestMapping("/teacher")
public class TeacherCredentialsDownloadController {

	private static final Logger log = LoggerFactory.getLogger(TeacherCredentialsDownloadController.class);

	private final TeacherStudentBean teacherStudentBean;

	public TeacherCredentialsDownloadController(TeacherStudentBean teacherStudentBean) {
		this.teacherStudentBean = teacherStudentBean;
	}

	@PreAuthorize("hasRole('TEACHER')")
	@GetMapping("/import-credentials")
	public ResponseEntity<Resource> downloadCredentials(@AuthenticationPrincipal UserPrincipal principal) {
		if (!teacherStudentBean.isHasCredentials()) {
			log.info("downloadCredentials: no credentials held for teacher={}",
					principal != null ? principal.getId() : null);
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}

		byte[] csv = teacherStudentBean.buildCredentialsCsv();
		log.info("downloadCredentials: streaming {} bytes for teacher={}", csv.length,
				principal != null ? principal.getId() : null);

		return ResponseEntity.ok()
				.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"credentials.csv\"")
				.contentType(MediaType.parseMediaType("text/csv"))
				.body(new ByteArrayResource(csv));
	}
}
