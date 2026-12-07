package com.wms.builder;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A document someone attached to a change request's conversation, such as a requirements document. */
@Entity
@Table(name = "builder_documents")
public class ChangeDocument {

    @Id
    private UUID id;

    @Column(name = "change_id", nullable = false, updatable = false)
    private UUID changeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    private Documents.Kind kind;

    @Column(length = 200, updatable = false)
    private String name;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private int sizeBytes;

    @Column(updatable = false)
    private Integer pages;

    /** The file as it was attached, base64. */
    @Column(nullable = false, updatable = false, columnDefinition = "TEXT")
    private String original;

    /** What the agent reads of a Word or text document; none for a PDF, which is sent as it is. */
    @Column(updatable = false, columnDefinition = "TEXT")
    private String readable;

    @Column(name = "added_by", nullable = false, length = 40, updatable = false)
    private String addedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ChangeDocument() {
        // for JPA
    }

    ChangeDocument(UUID changeId, Documents.Read read, String name, int sizeBytes, String original, String addedBy, Instant now) {
        this.id = UUID.randomUUID();
        this.changeId = changeId;
        this.kind = read.kind();
        this.name = name;
        this.sizeBytes = sizeBytes;
        this.pages = read.pages();
        this.original = original;
        this.readable = read.text();
        this.addedBy = addedBy;
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public UUID getChangeId() { return changeId; }
    public Documents.Kind getKind() { return kind; }
    public String getName() { return name; }
    public int getSizeBytes() { return sizeBytes; }
    public Integer getPages() { return pages; }
    public String getOriginal() { return original; }
    public String getReadable() { return readable; }
    public String getAddedBy() { return addedBy; }
    public Instant getCreatedAt() { return createdAt; }

    /** What the agent is sent: a PDF as it is, base64; anything else as its text. */
    String forAgent() {
        return kind == Documents.Kind.PDF ? original : readable;
    }
}
