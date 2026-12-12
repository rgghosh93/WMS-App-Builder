package com.wms.builder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Where change requests are kept. */
interface ChangeRequestRepository extends JpaRepository<ChangeRequest, UUID> {

    @Query(value = "select nextval('builder_change_seq')", nativeQuery = true)
    long nextNumber();

    List<ChangeRequest> findAllByOrderByUpdatedAtDesc();

    /** Approves the plan proposed in {@code callId}, unless a plan was approved already. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.planCallId = :callId, c.planApprovedBy = :by, c.planApprovedAt = :now, c.updatedAt = :now "
            + "where c.id = :id and c.planApprovedAt is null")
    int approvePlan(@Param("id") UUID id, @Param("callId") String callId, @Param("by") String by, @Param("now") Instant now);

    /** Starts regression tests on {@code commit}, unless they are running already. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.testsState = com.wms.builder.ChangeRequest.TestsState.RUNNING, c.testsCommit = :commit, "
            + "c.testsStartedBy = :by, c.testsStartedAt = :now, c.testsFinishedAt = null, c.testsReport = null "
            + "where c.id = :id and (c.testsState is null or c.testsState <> com.wms.builder.ChangeRequest.TestsState.RUNNING)")
    int testsStarted(@Param("id") UUID id, @Param("commit") String commit, @Param("by") String by, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.testsState = :state, c.testsReport = :report, c.testsFinishedAt = :now where c.id = :id")
    int testsFinished(@Param("id") UUID id, @Param("state") ChangeRequest.TestsState state, @Param("report") String report,
                      @Param("now") Instant now);

    /** Tests that were running when the App Builder stopped didn't finish. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.testsState = com.wms.builder.ChangeRequest.TestsState.STOPPED, c.testsFinishedAt = :now "
            + "where c.testsState = com.wms.builder.ChangeRequest.TestsState.RUNNING")
    int stopAllTests(@Param("now") Instant now);

    /** Starts the agent on it, unless it already is. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.working = true, c.stopRequested = false, c.lastProblem = null, c.attention = null, "
            + "c.attentionAt = null, c.updatedAt = :now "
            + "where c.id = :id and c.working = false and c.status <> com.wms.builder.ChangeRequest.Status.DISCARDED")
    int startWorking(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.stopRequested = true where c.id = :id and c.working = true")
    int requestStop(@Param("id") UUID id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.inputTokens = c.inputTokens + :input, c.outputTokens = c.outputTokens + :output, "
            + "c.updatedAt = :now where c.id = :id")
    int addUsage(@Param("id") UUID id, @Param("input") long input, @Param("output") long output, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.working = false, c.stopRequested = false, c.lastProblem = :problem, "
            + "c.updatedAt = :now where c.id = :id")
    int stopWorking(@Param("id") UUID id, @Param("problem") String problem, @Param("now") Instant now);

    /** After a restart nothing is being worked on, whatever was said before. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.working = false, c.stopRequested = false, c.lastProblem = :problem, "
            + "c.attention = com.wms.builder.ChangeRequest.Attention.PROBLEM, c.attentionAt = :now "
            + "where c.working = true")
    int stopAllWork(@Param("problem") String problem, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.status = com.wms.builder.ChangeRequest.Status.ACCEPTED, c.acceptedAt = :now, "
            + "c.acceptedBy = :by, c.acceptedCommit = :commit, c.attention = null, c.attentionAt = null, c.updatedAt = :now "
            + "where c.id = :id")
    int accepted(@Param("id") UUID id, @Param("by") String by, @Param("commit") String commit, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.attention = :attention, c.attentionAt = :now where c.id = :id")
    int needsAttention(@Param("id") UUID id, @Param("attention") ChangeRequest.Attention attention, @Param("now") Instant now);

    /** The change requests someone asked for that need them, latest first. */
    List<ChangeRequest> findByRequestedByAndAttentionIsNotNullOrderByAttentionAtDesc(String requestedBy);

    /** Closes it; the agent stops after the step it is on, if it is working. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.status = com.wms.builder.ChangeRequest.Status.DISCARDED, c.discardedAt = :now, "
            + "c.discardedBy = :by, c.discardReason = :reason, c.stopRequested = true, c.updatedAt = :now "
            + "where c.id = :id and c.status <> com.wms.builder.ChangeRequest.Status.DISCARDED")
    int discard(@Param("id") UUID id, @Param("by") String by, @Param("reason") String reason, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.status = :status, c.discardedAt = null, c.discardedBy = null, c.discardReason = null, "
            + "c.updatedAt = :now where c.id = :id and c.status = com.wms.builder.ChangeRequest.Status.DISCARDED")
    int reopen(@Param("id") UUID id, @Param("status") ChangeRequest.Status status, @Param("now") Instant now);

    /** Starts writing the final summary, unless it is being written already. */
    /** Not when it was last changed: this only says where it is listed. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.functionalArea = :area where c.id = :id")
    int setFunctionalArea(@Param("id") UUID id, @Param("area") String area);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.summaryState = com.wms.builder.ChangeRequest.SummaryState.WRITING, c.summaryBy = :by, "
            + "c.summaryProblem = null where c.id = :id "
            + "and (c.summaryState is null or c.summaryState <> com.wms.builder.ChangeRequest.SummaryState.WRITING)")
    int summaryStarted(@Param("id") UUID id, @Param("by") String by);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.summaryState = com.wms.builder.ChangeRequest.SummaryState.READY, c.summary = :summary, "
            + "c.summaryAt = :now, c.summaryProblem = null where c.id = :id")
    int summaryWritten(@Param("id") UUID id, @Param("summary") String summary, @Param("now") Instant now);

    /** It couldn't be written; an earlier summary, if there is one, stays. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.summaryState = com.wms.builder.ChangeRequest.SummaryState.FAILED, "
            + "c.summaryProblem = :problem where c.id = :id")
    int summaryFailed(@Param("id") UUID id, @Param("problem") String problem);

    /** After a restart, nothing is being written any more. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ChangeRequest c set c.summaryState = com.wms.builder.ChangeRequest.SummaryState.FAILED, "
            + "c.summaryProblem = :problem where c.summaryState = com.wms.builder.ChangeRequest.SummaryState.WRITING")
    int stopAllSummaries(@Param("problem") String problem);
}
