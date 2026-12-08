package com.wms.marketplace.environments;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A customer's WMS environment, and the key it gave the marketplace to read its change requests. */
@Entity
@Table(name = "environments")
public class Environment {

    @Id
    private UUID id;

    @Column(nullable = false, length = 100)
    private String customer;

    @Column(nullable = false, length = 100)
    private String name;

    /** Where the environment is, like https://wms-builder.onrender.com. */
    @Column(nullable = false, length = 300)
    private String url;

    /** Never shown: it only goes to the environment itself. */
    @Column(name = "feed_key", nullable = false, length = 200)
    private String feedKey;

    /** Whether the App Builder is switched on there, as it said when last read. */
    @Column
    private Boolean builder;

    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    /** Why it couldn't be read the last time it was tried; none if it could. */
    @Column(name = "last_problem", length = 500)
    private String lastProblem;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false, length = 40, updatable = false)
    private String createdBy;

    protected Environment() {
        // for JPA
    }

    Environment(String customer, String name, String url, String feedKey, String createdBy, Instant now) {
        this.id = UUID.randomUUID();
        this.customer = customer;
        this.name = name;
        this.url = url;
        this.feedKey = feedKey;
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public String getCustomer() { return customer; }
    public String getName() { return name; }
    public String getUrl() { return url; }
    String getFeedKey() { return feedKey; }
    public Boolean getBuilder() { return builder; }
    public Instant getLastSyncedAt() { return lastSyncedAt; }
    public String getLastProblem() { return lastProblem; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }

    void change(String customer, String name, String url, String feedKey) {
        this.customer = customer;
        this.name = name;
        this.url = url;
        if (feedKey != null) {
            this.feedKey = feedKey;
        }
    }

    void read(boolean builder, Instant at) {
        this.builder = builder;
        this.lastSyncedAt = at;
        this.lastProblem = null;
    }

    void couldNotRead(String problem) {
        this.lastProblem = problem.length() <= 500 ? problem : problem.substring(0, 497) + "…";
    }
}
