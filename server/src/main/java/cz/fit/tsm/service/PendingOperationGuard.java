package cz.fit.tsm.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.ServerOperationRepository;

/**
 * Item 2: prevents a teacher from stacking duplicate requests of the same kind.
 *
 * <p>While an operation of a given type for a given course by a given requester
 * is still PENDING (awaiting admin approval), a second request of the same kind
 * is rejected with 422 — the teacher should edit the pending request rather than
 * create another. Once the first request is fulfilled (approved and applied, or
 * rejected/failed), a fresh request of the same kind is allowed again.
 *
 * <p>All the {@code requestXxx} services call this once, immediately before they
 * enqueue, so the rule lives in one place.
 */
@Component
public class PendingOperationGuard {

	private final ServerOperationRepository operationRepository;

	public PendingOperationGuard(ServerOperationRepository operationRepository) {
		this.operationRepository = operationRepository;
	}

	/**
	 * @throws ResponseStatusException 422 if a PENDING operation of {@code type}
	 *                                 for {@code courseId} by {@code requesterId}
	 *                                 already exists.
	 */
	public void assertNoDuplicatePending(ServerOperationType type, UUID courseId, UUID requesterId) {
		if (operationRepository.existsPendingOfTypeForCourseByRequester(type, courseId, requesterId)) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
					"A request of this kind for this course is already pending approval. "
							+ "Edit the pending request instead of creating another.");
		}
	}
}
