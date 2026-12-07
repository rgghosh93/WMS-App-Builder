package com.wms.builder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Where the documents attached to change requests are kept. */
interface ChangeDocumentRepository extends JpaRepository<ChangeDocument, UUID> {

    List<ChangeDocument> findByChangeId(UUID changeId);

    Optional<ChangeDocument> findByIdAndChangeId(UUID id, UUID changeId);

    long countByChangeId(UUID changeId);

    @Query("select coalesce(sum(d.sizeBytes), 0) from ChangeDocument d where d.changeId = ?1")
    long totalSize(UUID changeId);
}
