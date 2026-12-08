package com.wms.marketplace.admins;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Someone signed in. Only a hash of the session's token is kept. */
@Entity
@Table(name = "admin_sessions")
public class AdminSession {

    @Id
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "admin_id", nullable = false, updatable = false)
    private UUID adminId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected AdminSession() {
        // for JPA
    }

    AdminSession(String tokenHash, UUID adminId, Instant now, Instant expiresAt) {
        this.tokenHash = tokenHash;
        this.adminId = adminId;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    UUID getAdminId() { return adminId; }
    Instant getExpiresAt() { return expiresAt; }
}
