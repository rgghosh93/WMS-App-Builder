package com.wms.marketplace.environments;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface EnvironmentRepository extends JpaRepository<Environment, UUID> {

    List<Environment> findAllByOrderByCustomerAscNameAsc();

    boolean existsByCustomerIgnoreCaseAndNameIgnoreCase(String customer, String name);
}
