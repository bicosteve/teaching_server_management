package cz.fit.tsm.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "server_operation_projects")
public class ServerOperationProject {

    @Id
    @Column(name = "operation_id", nullable = false)
    private UUID operationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    protected ServerOperationProject() {
    }

    public ServerOperationProject(UUID operationId, UUID projectId) {
        this.operationId = operationId;
        this.projectId = projectId;
    }

    public UUID getOperationId() {
        return operationId;
    }

    public UUID getProjectId() {
        return projectId;
    }
}
