package cz.fit.tsm.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.ServerOperationStudent;

public interface ServerOperationStudentRepository
        extends JpaRepository<ServerOperationStudent, UUID> {

    Optional<ServerOperationStudent> findByOperationId(UUID operationId);

    List<ServerOperationStudent> findAllByStudentId(UUID studentId);
}
