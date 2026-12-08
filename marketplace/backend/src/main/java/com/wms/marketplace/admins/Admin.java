package com.wms.marketplace.admins;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Someone in R&D who uses the marketplace. */
@Entity
@Table(name = "admins")
public class Admin {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, length = 40, updatable = false)
    private String userId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "password_hash", nullable = false, length = 200)
    private String passwordHash;

    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", length = 40, updatable = false)
    private String createdBy;

    protected Admin() {
        // for JPA
    }

    Admin(String userId, String name, String passwordHash, String createdBy, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.name = name;
        this.passwordHash = passwordHash;
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public String getUserId() { return userId; }
    public String getName() { return name; }
    String getPasswordHash() { return passwordHash; }
    int getFailedAttempts() { return failedAttempts; }
    Instant getLockedUntil() { return lockedUntil; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }

    void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    void failed(int most, java.time.Duration lockout, Instant now) {
        failedAttempts++;
        if (failedAttempts >= most) {
            lockedUntil = now.plus(lockout);
            failedAttempts = 0;
        }
    }

    void succeeded() {
        failedAttempts = 0;
        lockedUntil = null;
    }
}
