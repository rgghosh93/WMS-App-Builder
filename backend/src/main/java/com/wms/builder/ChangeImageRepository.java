package com.wms.builder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Where the pictures added to change requests are kept. */
interface ChangeImageRepository extends JpaRepository<ChangeImage, UUID> {

    List<ChangeImage> findByChangeId(UUID changeId);

    Optional<ChangeImage> findByIdAndChangeId(UUID id, UUID changeId);

    long countByChangeId(UUID changeId);
}
