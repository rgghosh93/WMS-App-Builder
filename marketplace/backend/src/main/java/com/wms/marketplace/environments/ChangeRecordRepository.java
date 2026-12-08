package com.wms.marketplace.environments;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface ChangeRecordRepository extends JpaRepository<ChangeRecord, UUID> {

    List<ChangeRecord> findByEnvironmentId(UUID environmentId);

    List<ChangeRecord> findByEnvironmentIdOrderByUpdatedAtDesc(UUID environmentId);
}
