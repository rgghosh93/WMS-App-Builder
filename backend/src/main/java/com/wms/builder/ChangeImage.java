package com.wms.builder;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A picture someone added to a change request's conversation, usually a screenshot of a WMS screen. */
@Entity
@Table(name = "builder_images")
public class ChangeImage {

    @Id
    private UUID id;

    @Column(name = "change_id", nullable = false, updatable = false)
    private UUID changeId;

    @Column(name = "media_type", nullable = false, length = 20, updatable = false)
    private String mediaType;

    @Column(length = 200, updatable = false)
    private String name;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private int sizeBytes;

    /** The picture, base64. */
    @Column(nullable = false, updatable = false, columnDefinition = "TEXT")
    private String data;

    @Column(name = "added_by", nullable = false, length = 40, updatable = false)
    private String addedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ChangeImage() {
        // for JPA
    }

    ChangeImage(UUID changeId, String mediaType, String name, int sizeBytes, String data, String addedBy, Instant now) {
        this.id = UUID.randomUUID();
        this.changeId = changeId;
        this.mediaType = mediaType;
        this.name = name;
        this.sizeBytes = sizeBytes;
        this.data = data;
        this.addedBy = addedBy;
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public UUID getChangeId() { return changeId; }
    public String getMediaType() { return mediaType; }
    public String getName() { return name; }
    public int getSizeBytes() { return sizeBytes; }
    public String getData() { return data; }
    public String getAddedBy() { return addedBy; }
    public Instant getCreatedAt() { return createdAt; }
}
