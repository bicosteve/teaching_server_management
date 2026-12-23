package cz.fit.tsm.dto;

import java.util.UUID;

import cz.fit.tsm.model.ServerOperationStatus;

/**
 * Response for a provisioning-only recovery request. Carries only the queued
 * operation identity, its initial status and the fixed target count; it never
 * carries credentials, set-password links or personal data.
 */
public record StudentProvisioningResponse(
		UUID operationId,
		ServerOperationStatus status,
		int targetCount) {
}
