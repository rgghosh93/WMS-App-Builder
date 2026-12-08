package com.wms.marketplace.admins;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface AdminRepository extends JpaRepository<Admin, UUID> {

    Optional<Admin> findByUserIdIgnoreCase(String userId);

    List<Admin> findAllByOrderByNameAsc();
}
