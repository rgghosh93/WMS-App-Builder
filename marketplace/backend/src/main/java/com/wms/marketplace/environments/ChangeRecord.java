package com.wms.marketplace.environments;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A change request of a customer environment, as it was when the environment was last read. */
@Entity
@Table(name = "change_requests")
public class ChangeRecord {

    @Id
    private UUID id;

    @Column(name = "environment_id", nullable = false, updatable = false)
    private UUID environmentId;

    /** Its id in the environment. */
    @Column(name = "remote_id", nullable = false, updatable = false)
    private UUID remoteId;

    @Column(nullable = false, length = 20)
    private String number;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "requested_by", length = 40)
    private String requestedBy;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "accepted_by", length = 40)
    private String acceptedBy;

    @Column(name = "summary_state", length = 20)
    private String summaryState;

    /** The final summary as JSON, as the environment wrote it. */
    @Column(name = "summary")
    private String summary;

    @Column(name = "summary_by", length = 40)
    private String summaryBy;

    @Column(name = "summary_at")
    private Instant summaryAt;

    @Column(name = "summary_problem", length = 500)
    private String summaryProblem;

    /** The approved plan's business part, as JSON. */
    @Column(name = "plan")
    private String plan;

    /** The tokens each model used building it, as JSON. */
    @Column(name = "token_usage")
    private String tokenUsage;

    /** The feature it was grouped into; none until it is grouped. */
    @Column(name = "feature_id")
    private UUID featureId;

    @Column(name = "grouping_problem", length = 500)
    private String groupingProblem;

    protected ChangeRecord() {
        // for JPA
    }

    ChangeRecord(UUID environmentId, UUID remoteId) {
        this.id = UUID.randomUUID();
        this.environmentId = environmentId;
        this.remoteId = remoteId;
    }

    void update(Feed.Change c, String summaryJson, String planJson, String usageJson) {
        this.plan = planJson;
        this.tokenUsage = usageJson;
        this.number = cut(c.number(), 20);
        this.title = cut(c.title(), 200);
        this.status = cut(c.status(), 20);
        this.requestedBy = cut(c.requestedBy(), 40);
        this.createdAt = c.createdAt();
        this.updatedAt = c.updatedAt();
        this.acceptedAt = c.acceptedAt();
        this.acceptedBy = cut(c.acceptedBy(), 40);
        Feed.Summary s = c.summary();
        this.summaryState = s == null ? null : cut(s.state(), 20);
        this.summary = summaryJson;
        this.summaryBy = s == null ? null : cut(s.by(), 40);
        this.summaryAt = s == null ? null : s.at();
        this.summaryProblem = s == null ? null : cut(s.problem(), 500);
    }

    private static String cut(String text, int most) {
        return text == null || text.length() <= most ? text : text.substring(0, most);
    }

    public UUID getId() { return id; }
    public UUID getEnvironmentId() { return environmentId; }
    public UUID getRemoteId() { return remoteId; }
    public String getNumber() { return number; }
    public String getTitle() { return title; }
    public String getStatus() { return status; }
    public String getRequestedBy() { return requestedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public String getAcceptedBy() { return acceptedBy; }
    public String getSummaryState() { return summaryState; }
    public String getSummary() { return summary; }
    public String getSummaryBy() { return summaryBy; }
    public Instant getSummaryAt() { return summaryAt; }
    public String getSummaryProblem() { return summaryProblem; }
    public String getPlan() { return plan; }
    public String getTokenUsage() { return tokenUsage; }
    public UUID getFeatureId() { return featureId; }
    public String getGroupingProblem() { return groupingProblem; }

    public void groupInto(UUID featureId) {
        this.featureId = featureId;
        this.groupingProblem = null;
    }

    public void couldNotGroup(String problem) {
        this.groupingProblem = problem.length() <= 500 ? problem : problem.substring(0, 497) + "…";
    }
}
