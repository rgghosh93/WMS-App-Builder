package com.wms.marketplace.admins;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface AdminSessionRepository extends JpaRepository<AdminSession, String> {

    @Modifying
    @Query("delete from AdminSession s where s.adminId = :adminId")
    int deleteByAdmin(@Param("adminId") UUID adminId);

    @Modifying
    @Query("delete from AdminSession s where s.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
