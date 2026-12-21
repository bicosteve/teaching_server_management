package cz.fit.tsm.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.service.StudentImportPayload;

public record ServerOperationResponse(
		UUID id,
		ServerOperationType type,
		ServerOperationStatus status,
		String target,
		UUID requestedBy,
		String requestedByName,
		UUID approvedBy,
		String approvedByName,
		Map<String, Object> payload,
		Instant createdAt,
		Instant approvedAt,
		Instant executedAt,
		String executionResult) {

	public record PayloadField(String key, String label, String value) {

		public boolean markdown() {
			return "description".equals(key);
		}
	}

	public record MetaField(String labelKey, Object value) {
	}

	/** Created timestamp as "dd MMM yyyy, HH:mm" in the app's local zone. */
	public String createdAtDisplay() {
		return cz.fit.tsm.faces.common.DateTimeDisplay.format(createdAt);
	}

	/** Approved timestamp as "dd MMM yyyy, HH:mm" in the app's local zone. */
	public String approvedAtDisplay() {
		return cz.fit.tsm.faces.common.DateTimeDisplay.format(approvedAt);
	}

	/** Executed timestamp as "dd MMM yyyy, HH:mm" in the app's local zone. */
	public String executedAtDisplay() {
		return cz.fit.tsm.faces.common.DateTimeDisplay.format(executedAt);
	}

	public static ServerOperationResponse from(ServerOperation operation, String requestedByName,
			String approvedByName, String linkedCourseName, String linkedCourseAcademicYear,
			Map<String, Object> teamProvisioning, Map<String, Object> deletionProvisioning,
			Map<String, Object> folderProvisioning, Map<String, Object> submissionScan,
			Map<String, Object> archiveProvisioning, Map<String, Object> studentProvisioning) {
		Map<String, Object> payload = new LinkedHashMap<>(operation.getPayload());
		if (operation.getType() == ServerOperationType.IMPORT_STUDENTS) {
			Map<String, Object> provisioning = new LinkedHashMap<>();
			provisioning.put("name", linkedCourseName);
			provisioning.put("academic_year", linkedCourseAcademicYear);
			provisioning.put("students", StudentImportPayload.provisioningStudents(operation.getPayload()));
			payload.put("provisioning", provisioning);
		}
		else if (operation.getType() == ServerOperationType.IMPORT_TEAMS && teamProvisioning != null) {
			payload.put("provisioning", teamProvisioning);
		}
		else if (operation.getType() == ServerOperationType.DELETE_STUDENTS && deletionProvisioning != null) {
			payload.put("provisioning", deletionProvisioning);
		}
		else if (operation.getType() == ServerOperationType.PROVISION_FOLDERS && folderProvisioning != null) {
			payload.put("provisioning", folderProvisioning);
		}
		else if (operation.getType() == ServerOperationType.SCAN_SUBMISSIONS && submissionScan != null) {
			payload.put("scan", submissionScan);
		}
		else if ((operation.getType() == ServerOperationType.ARCHIVE_COURSE
				|| operation.getType() == ServerOperationType.UNARCHIVE_COURSE) && archiveProvisioning != null) {
			payload.put("provisioning", archiveProvisioning);
		}
		else if (operation.getType() == ServerOperationType.PROVISION_STUDENTS
				&& studentProvisioning != null) {
			payload.put("provisioning", studentProvisioning);
		}
		String target = blankToNull(stringValue(payload.get("previous_name")));
		if (target == null) {
			target = blankToNull(linkedCourseName);
		}
		if (target == null) {
			target = stringValue(payload.get("name"));
		}
		return new ServerOperationResponse(
				operation.getId(),
				operation.getType(),
				operation.getStatus(),
				target,
				operation.getRequestedBy(),
				requestedByName,
				operation.getApprovedBy(),
				approvedByName,
				payload,
				operation.getCreatedAt(),
				operation.getApprovedAt(),
				operation.getExecutedAt(),
				operation.getExecutionResult());
	}

	public List<PayloadField> payloadFields() {
		return payload.entrySet().stream()
				.map(e -> new PayloadField(e.getKey(), humanizeKey(e.getKey()), stringValue(e.getValue())))
				.toList();
	}

	public List<MetaField> metaFields() {
		return List.of(
				new MetaField("admin.operations.target", target),
				new MetaField("admin.operations.requestedBy", requestedByName),
				new MetaField("admin.operations.approvedBy", approvedByName),
				new MetaField("admin.operations.createdAt", createdAtDisplay()),
				new MetaField("admin.operations.approvedAt", approvedAtDisplay()),
				new MetaField("admin.operations.executedAt", executedAtDisplay()),
				new MetaField("admin.operations.executionResult", executionResult));
	}

	public String statusSeverity() {
		return switch (status) {
			case PENDING -> "warn";
			case APPROVED -> "info";
			case COMPLETED -> "success";
			case REJECTED, FAILED -> "danger";
		};
	}

	public String statusTooltipKey() {
		return "operation.status." + status.name();
	}

	public boolean editable() {
		return status != ServerOperationStatus.COMPLETED;
	}

	public boolean pending() {
		return status == ServerOperationStatus.PENDING;
	}

	private static String humanizeKey(String key) {
		if (key == null || key.isBlank()) {
			return key;
		}
		return Arrays.stream(key.replace('-', '_').split("_"))
				.filter(part -> !part.isEmpty())
				.map(part -> Character.toUpperCase(part.charAt(0)) + part.substring(1).toLowerCase())
				.collect(Collectors.joining(" "));
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value;
	}

	private static String stringValue(Object value) {
		return value == null ? null : String.valueOf(value);
	}
}
