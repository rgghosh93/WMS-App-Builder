package com.wms.marketplace.features;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** What a group of change requests does for the business, in one area of the WMS, whichever environments built it. */
@Entity
@Table(name = "features")
public class Feature {

    @Id
    private UUID id;

    @Column(nullable = false, length = 60)
    private String area;

    @Column(nullable = false, length = 120)
    private String name;

    /** The business problem it solves. */
    @Column(nullable = false, length = 1000)
    private String problem;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Feature() {
        // for JPA
    }

    Feature(String area, String name, String problem, Instant now) {
        this.id = UUID.randomUUID();
        this.createdAt = now;
        change(area, name, problem, now);
    }

    void change(String area, String name, String problem, Instant now) {
        this.area = cut(area, 60);
        this.name = cut(name, 120);
        this.problem = cut(problem, 1000);
        this.updatedAt = now;
    }

    private static String cut(String text, int most) {
        String t = text.strip();
        return t.length() <= most ? t : t.substring(0, most - 1) + "…";
    }

    public UUID getId() { return id; }
    public String getArea() { return area; }
    public String getName() { return name; }
    public String getProblem() { return problem; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
