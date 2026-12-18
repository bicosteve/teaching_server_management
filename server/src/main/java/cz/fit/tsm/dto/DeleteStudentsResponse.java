package cz.fit.tsm.dto;

import java.time.Instant;
import java.util.UUID;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;

public record DeleteStudentsResponse(
		UUID operationId,
		ServerOperationStatus status,
		int targetCount,
		Instant createdAt) {

	public static DeleteStudentsResponse from(ServerOperation op, int targetCount) {
		return new DeleteStudentsResponse(op.getId(), op.getStatus(), targetCount, op.getCreatedAt());
	}
}
