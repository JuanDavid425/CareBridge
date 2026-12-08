package org.carebridge.api.review;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.CarePlanEvent;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.cases.CaseStatus;
import org.carebridge.api.extraction.ExtractionStore;
import org.carebridge.api.extraction.ProposalNotFoundException;
import org.carebridge.api.extraction.TaskProposal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL-backed {@link ProposalReviewStore}. Lock order: proposal row, then the source
 * document row (shared, so a concurrent new note version waits or wins first), then the plan row.
 * The V8 trigger refuses any second decision whatever the caller does.
 */
@Repository
@ConditionalOnProperty(name = "carebridge.extraction.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcProposalReviewStore implements ProposalReviewStore {

    private final JdbcClient jdbc;
    private final ExtractionStore proposals;

    public JdbcProposalReviewStore(JdbcClient jdbc, ExtractionStore proposals) {
        this.jdbc = jdbc;
        this.proposals = proposals;
    }

    private record Locked(UUID planId, UUID documentId, int sourceVersion, String status) {
    }

    @Override
    @Transactional
    public Result accept(UUID caseId, UUID careUnitId, UUID proposalId, Approval approval, UUID reviewerId) {
        Locked locked = lock(caseId, proposalId);
        Result early = precheck(caseId, proposalId, locked, reviewerId);
        if (early != null) {
            return early;
        }
        int revision = jdbc.sql("""
                UPDATE care_plans SET revision = revision + 1, updated_at = now()
                 WHERE id = :plan
                RETURNING revision
                """)
                .param("plan", locked.planId())
                .query(Integer.class)
                .single();
        TaskContent task = approval.task();
        UUID taskId = jdbc.sql("""
                INSERT INTO care_plan_tasks
                    (plan_id, case_id, care_unit_id, origin, proposal_id, kind, title, instructions, audience,
                     due_date, created_by)
                VALUES (:plan, :case, :unit, 'proposal', :proposal, :kind, :title, :instructions, :audience,
                        :due, :actor)
                RETURNING id
                """)
                .param("plan", locked.planId())
                .param("case", caseId)
                .param("unit", careUnitId)
                .param("proposal", proposalId)
                .param("kind", task.kind().code())
                .param("title", task.title())
                .param("instructions", task.instructions())
                .param("audience", task.audience().code())
                .param("due", Date.valueOf(task.dueDate()))
                .param("actor", reviewerId)
                .query(UUID.class)
                .single();
        jdbc.sql("""
                INSERT INTO care_plan_events
                    (plan_id, task_id, actor_id, type, changed_fields, task_version, plan_revision, after_sha256)
                VALUES (:plan, :task, :actor, :type, COALESCE(string_to_array(NULLIF(:fields, ''), ','), '{}'), 1,
                        :revision, :after)
                """)
                .param("plan", locked.planId())
                .param("task", taskId)
                .param("actor", reviewerId)
                .param("type", CarePlanEvent.TASK_FROM_PROPOSAL)
                .param("fields", String.join(",", approval.editedFields()))
                .param("revision", revision)
                .param("after", task.sha256())
                .update();
        jdbc.sql("""
                UPDATE task_proposals
                   SET status = :status, reviewed_by = :actor, reviewed_at = now(),
                       edited_fields = COALESCE(string_to_array(NULLIF(:fields, ''), ','), '{}'),
                       proposed_due_date = :proposedDue, approved_kind = :kind, approved_title = :title,
                       approved_instructions = :instructions, approved_audience = :audience, approved_due_date = :due
                 WHERE id = :id
                """)
                .param("status", approval.editedFields().isEmpty() ? TaskProposal.ACCEPTED : TaskProposal.EDITED)
                .param("actor", reviewerId)
                .param("fields", String.join(",", approval.editedFields()))
                .param("proposedDue", approval.proposedDueDate() == null ? null
                        : Date.valueOf(approval.proposedDueDate()))
                .param("kind", task.kind().code())
                .param("title", task.title())
                .param("instructions", task.instructions())
                .param("audience", task.audience().code())
                .param("due", Date.valueOf(task.dueDate()))
                .param("id", proposalId)
                .update();
        return new Result(Outcome.DECIDED, reload(caseId, proposalId), taskId, revision);
    }

    @Override
    @Transactional
    public Result reject(UUID caseId, UUID proposalId, String reason, UUID reviewerId) {
        Locked locked = lock(caseId, proposalId);
        Result early = precheck(caseId, proposalId, locked, reviewerId);
        if (early != null) {
            return early;
        }
        jdbc.sql("""
                UPDATE task_proposals
                   SET status = 'rejected', reviewed_by = :actor, reviewed_at = now(), decision_reason = :reason
                 WHERE id = :id
                """)
                .param("actor", reviewerId)
                .param("reason", reason)
                .param("id", proposalId)
                .update();
        return new Result(Outcome.DECIDED, reload(caseId, proposalId), null, null);
    }

    @Override
    @Transactional
    public int supersedeStale(UUID caseId, UUID reviewerId) {
        // Locks the documents first (shared) so the versions compared are the ones that stay current.
        return jdbc.sql("""
                WITH docs AS (
                    SELECT id, current_version FROM source_documents WHERE case_id = :case FOR SHARE
                )
                UPDATE task_proposals p
                   SET status = 'superseded', reviewed_by = :actor, reviewed_at = now(),
                       superseded_by_version = d.current_version
                  FROM docs d
                 WHERE p.case_id = :case AND p.status = 'pending' AND p.source_document_id = d.id
                   AND d.current_version > p.source_version
                """)
                .param("case", caseId)
                .param("actor", reviewerId)
                .update();
    }

    private Locked lock(UUID caseId, UUID proposalId) {
        return jdbc.sql("""
                SELECT plan_id, source_document_id, source_version, status
                  FROM task_proposals WHERE id = :id AND case_id = :case FOR UPDATE
                """)
                .param("id", proposalId)
                .param("case", caseId)
                .query((rs, n) -> new Locked(rs.getObject("plan_id", UUID.class),
                        rs.getObject("source_document_id", UUID.class), rs.getInt("source_version"),
                        rs.getString("status")))
                .optional()
                .orElseThrow(ProposalNotFoundException::new);
    }

    /** Already decided, or stale (then marked superseded here); null when the decision may proceed. */
    private Result precheck(UUID caseId, UUID proposalId, Locked locked, UUID reviewerId) {
        if (!TaskProposal.PENDING.equals(locked.status())) {
            return new Result(Outcome.ALREADY_DECIDED, reload(caseId, proposalId), null, null);
        }
        int current = jdbc.sql("SELECT current_version FROM source_documents WHERE id = :doc FOR SHARE")
                .param("doc", locked.documentId())
                .query(Integer.class)
                .single();
        if (current == locked.sourceVersion()) {
            return null;
        }
        jdbc.sql("""
                UPDATE task_proposals
                   SET status = 'superseded', reviewed_by = :actor, reviewed_at = now(), superseded_by_version = :v
                 WHERE id = :id
                """)
                .param("actor", reviewerId)
                .param("v", current)
                .param("id", proposalId)
                .update();
        return new Result(Outcome.SOURCE_CHANGED, reload(caseId, proposalId), null, null);
    }

    private TaskProposal reload(UUID caseId, UUID proposalId) {
        return proposals.proposal(caseId, proposalId).orElseThrow(ProposalNotFoundException::new);
    }

    @Override
    @Transactional(readOnly = true)
    public List<QueueEntry> queue(CaseScope scope, int limit) {
        if (scope.isEmpty()) {
            return List.of();
        }
        StringBuilder where = new StringBuilder(" WHERE tp.status = 'pending' AND c.status <> 'closed'");
        Map<String, Object> params = new HashMap<>();
        params.put("account", scope.accountId());
        params.put("limit", limit);
        switch (scope.kind()) {
            case CARE_TEAM -> {
                where.append(" AND c.care_unit_id IN (:units)")
                        .append(" AND EXISTS (SELECT 1 FROM case_assignments a")
                        .append(" WHERE a.case_id = c.id AND a.user_id = :account)");
                params.put("units", List.copyOf(scope.careUnitIds()));
            }
            case OWN_CASE -> where.append(" AND EXISTS (SELECT 1 FROM case_portal_links l")
                    .append(" WHERE l.case_id = c.id AND l.user_id = :account)");
            case NONE -> throw new IllegalStateException("empty scope");
        }
        return jdbc.sql("""
                SELECT c.id AS case_id, c.reference, pt.display_name, c.status, c.discharge_date,
                       d.id AS document_id, d.title, tp.source_version, d.current_version,
                       count(*) AS pending, min(tp.created_at) AS oldest
                  FROM task_proposals tp
                  JOIN discharge_cases c ON c.id = tp.case_id
                  JOIN patients pt ON pt.id = c.patient_id
                  JOIN source_documents d ON d.id = tp.source_document_id AND d.case_id = tp.case_id
                """ + where + """
                 GROUP BY c.id, c.reference, pt.display_name, c.status, c.discharge_date,
                          d.id, d.title, tp.source_version, d.current_version
                 ORDER BY min(tp.created_at), c.reference, d.title, d.id, tp.source_version
                 LIMIT :limit
                """)
                .params(params)
                .query(JdbcProposalReviewStore::queueEntry)
                .list();
    }

    private static QueueEntry queueEntry(ResultSet rs, int row) throws SQLException {
        return new QueueEntry(rs.getObject("case_id", UUID.class), rs.getString("reference"),
                rs.getString("display_name"), CaseStatus.fromCode(rs.getString("status")),
                rs.getObject("discharge_date", LocalDate.class), rs.getObject("document_id", UUID.class),
                rs.getString("title"), rs.getInt("source_version"), rs.getInt("current_version"),
                rs.getInt("pending"), rs.getTimestamp("oldest").toInstant());
    }
}
