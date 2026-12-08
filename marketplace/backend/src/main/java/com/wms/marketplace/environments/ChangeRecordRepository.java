package com.wms.marketplace.environments;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ChangeRecordRepository extends JpaRepository<ChangeRecord, UUID> {

    List<ChangeRecord> findByEnvironmentId(UUID environmentId);

    List<ChangeRecord> findByEnvironmentIdOrderByUpdatedAtDesc(UUID environmentId);

    /** Accepted change requests not grouped into a feature yet, the earliest accepted first. */
    List<ChangeRecord> findByAcceptedAtIsNotNullAndFeatureIdIsNullOrderByAcceptedAtAsc();

    List<ChangeRecord> findByAcceptedAtIsNotNull();

    List<ChangeRecord> findByFeatureId(UUID featureId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update ChangeRecord c set c.featureId = null, c.groupingProblem = null")
    int ungroupAll();
}
