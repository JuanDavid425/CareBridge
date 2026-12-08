package org.carebridge.api.extraction;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL-backed {@link ExtractionStore}. The partial unique index {@code extraction_jobs_live_key}
 * makes concurrent starts for the same document version agree on one job; the V7 trigger refuses
 * any status move other than queued → running → succeeded | failed.
 */
@Repository
@ConditionalOnProperty(name = "carebridge.extraction.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcExtractionStore implements ExtractionStore {

    private static final String JOB_SELECT = """
            SELECT j.id, j.case_id, j.source_document_id, j.source_version, j.source_text_sha256, j.prompt_version,
                   j.prompt_sha256, j.provider, j.model, j.status, j.proposal_count, j.rejected_count,
                   j.rejection_codes, j.failure_code, j.requested_by, u.display_name AS requested_by_name,
                   j.created_at, j.started_at, j.finished_at
              FROM extraction_jobs j
              JOIN users u ON u.id = j.requested_by
            """;

    private static final String PROPOSAL_SELECT = """
            SELECT p.id, p.case_id, p.extraction_job_id, p.status, p.kind, p.title, p.instructions, p.audience,
                   p.due_in_days, p.confidence, p.source_document_id, p.source_version, p.source_text_sha256,
                   p.span_start, p.span_end, p.created_at, p.reviewed_by, ru.display_name AS reviewed_by_name,
                   p.reviewed_at, p.decision_reason, p.edited_fields, p.superseded_by_version, p.proposed_due_date,
                   p.approved_kind, p.approved_title, p.approved_instructions, p.approved_audience,
                   p.approved_due_date, t.id AS task_id
              FROM task_proposals p
              LEFT JOIN users ru ON ru.id = p.reviewed_by
              LEFT JOIN care_plan_tasks t ON t.proposal_id = p.id
            """;

    private final JdbcClient jdbc;

    public JdbcExtractionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Started createJob(NewJob job) {
        Optional<UUID> created = jdbc.sql("""
                INSERT INTO extraction_jobs
                    (case_id, care_unit_id, source_document_id, source_version, source_text_sha256,
                     prompt_version, prompt_sha256, provider, model, requested_by)
                VALUES (:case, :unit, :document, :version, :textSha, :promptVersion, :promptSha, :provider,
                        :model, :actor)
                ON CONFLICT (source_document_id, source_version, prompt_version, provider)
                    WHERE status <> 'failed' DO NOTHING
                RETURNING id
                """)
                .param("case", job.caseId())
                .param("unit", job.careUnitId())
                .param("document", job.documentId())
                .param("version", job.sourceVersion())
                .param("textSha", job.sourceTextSha256())
                .param("promptVersion", job.promptVersion())
                .param("promptSha", job.promptSha256())
                .param("provider", job.provider())
                .param("model", job.model())
                .param("actor", job.requestedBy())
                .query(UUID.class)
                .optional();
        if (created.isPresent()) {
            return new Started(load(created.get()), true);
        }
        // Another start won; its row is committed (the conflict waited for it), so it is visible here.
        // Scoped to the case as well, so a document id sent under another case never finds its job.
        ExtractionJob live = jdbc.sql(JOB_SELECT + """
                 WHERE j.case_id = :case AND j.source_document_id = :document AND j.source_version = :version
                   AND j.prompt_version = :promptVersion AND j.provider = :provider AND j.status <> 'failed'
                """)
                .param("document", job.documentId())
                .param("version", job.sourceVersion())
                .param("promptVersion", job.promptVersion())
                .param("provider", job.provider())
                .param("case", job.caseId())
                .query(JdbcExtractionStore::job)
                .optional()
                .orElseThrow(() -> new DataIntegrityViolationException("Live extraction job belongs to another case"));
        return new Started(live, false);
    }

    @Override
    @Transactional
    public boolean markRunning(UUID jobId) {
        return jdbc.sql("UPDATE extraction_jobs SET status = 'running', started_at = now() "
                        + "WHERE id = :id AND status = 'queued'")
                .param("id", jobId)
                .update() == 1;
    }

    @Override
    @Transactional
    public ExtractionJob complete(UUID jobId, List<SourceSpanValidator.ValidProposal> proposals,
            List<SourceSpanValidator.Rejection> rejected) {
        record Running(UUID caseId, UUID unitId, UUID documentId, int version, String textSha) {
        }
        Running job = jdbc.sql("""
                SELECT case_id, care_unit_id, source_document_id, source_version, source_text_sha256
                  FROM extraction_jobs WHERE id = :id AND status = 'running' FOR UPDATE
                """)
                .param("id", jobId)
                .query((rs, n) -> new Running(rs.getObject("case_id", UUID.class),
                        rs.getObject("care_unit_id", UUID.class), rs.getObject("source_document_id", UUID.class),
                        rs.getInt("source_version"), rs.getString("source_text_sha256")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("Extraction job " + jobId + " is not running"));
        if (!proposals.isEmpty()) {
            jdbc.sql("""
                    INSERT INTO care_plans (case_id, care_unit_id) VALUES (:case, :unit)
                    ON CONFLICT (case_id) DO NOTHING
                    """)
                    .param("case", job.caseId())
                    .param("unit", job.unitId())
                    .update();
            UUID planId = jdbc.sql("SELECT id FROM care_plans WHERE case_id = :case")
                    .param("case", job.caseId())
                    .query(UUID.class)
                    .single();
            for (SourceSpanValidator.ValidProposal p : proposals) {
                jdbc.sql("""
                        INSERT INTO task_proposals
                            (plan_id, case_id, extraction_job_id, kind, title, instructions, audience, due_in_days,
                             confidence, source_document_id, source_version, source_text_sha256, span_start,
                             span_end)
                        VALUES (:plan, :case, :job, :kind, :title, :instructions, :audience, :due, :confidence,
                                :document, :version, :textSha, :start, :end)
                        """)
                        .param("plan", planId)
                        .param("case", job.caseId())
                        .param("job", jobId)
                        .param("kind", p.kind().code())
                        .param("title", p.title())
                        .param("instructions", p.instructions())
                        .param("audience", p.audience().code())
                        .param("due", p.dueInDays())
                        .param("confidence", p.confidence().code())
                        .param("document", job.documentId())
                        .param("version", job.version())
                        .param("textSha", job.textSha())
                        .param("start", p.spanStart())
                        .param("end", p.spanEnd())
                        .update();
            }
        }
        jdbc.sql("""
                UPDATE extraction_jobs
                   SET status = 'succeeded', finished_at = now(), proposal_count = :proposals,
                       rejected_count = :rejected,
                       rejection_codes = COALESCE(string_to_array(NULLIF(:codes, ''), ','), '{}')
                 WHERE id = :id
                """)
                .param("id", jobId)
                .param("proposals", proposals.size())
                .param("rejected", rejected.size())
                .param("codes", String.join(",", rejected.stream().map(SourceSpanValidator.Rejection::encoded)
                        .toList()))
                .update();
        return load(jobId);
    }

    @Override
    @Transactional
    public ExtractionJob fail(UUID jobId, String failureCode) {
        int updated = jdbc.sql("""
                UPDATE extraction_jobs
                   SET status = 'failed', failure_code = :code, started_at = COALESCE(started_at, now()),
                       finished_at = now()
                 WHERE id = :id AND status IN ('queued', 'running')
                """)
                .param("id", jobId)
                .param("code", failureCode)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Extraction job " + jobId + " is already finished");
        }
        return load(jobId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ExtractionJob> job(UUID caseId, UUID jobId) {
        return jdbc.sql(JOB_SELECT + " WHERE j.id = :id AND j.case_id = :case")
                .param("id", jobId)
                .param("case", caseId)
                .query(JdbcExtractionStore::job)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExtractionJob> jobs(UUID caseId) {
        return jdbc.sql(JOB_SELECT + " WHERE j.case_id = :case ORDER BY j.created_at DESC, j.id")
                .param("case", caseId)
                .query(JdbcExtractionStore::job)
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public List<TaskProposal> proposals(UUID caseId, String status, UUID documentId) {
        return jdbc.sql(PROPOSAL_SELECT + """
                 WHERE p.case_id = :case
                   AND (CAST(:status AS text) IS NULL OR p.status = :status)
                   AND (CAST(:document AS uuid) IS NULL OR p.source_document_id = :document)
                 ORDER BY p.source_document_id, p.source_version, p.span_start, p.span_end, p.created_at, p.id
                """)
                .param("case", caseId)
                .param("status", status)
                .param("document", documentId)
                .query(JdbcExtractionStore::proposal)
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TaskProposal> proposal(UUID caseId, UUID proposalId) {
        return jdbc.sql(PROPOSAL_SELECT + " WHERE p.id = :id AND p.case_id = :case")
                .param("id", proposalId)
                .param("case", caseId)
                .query(JdbcExtractionStore::proposal)
                .optional();
    }

    private ExtractionJob load(UUID jobId) {
        return jdbc.sql(JOB_SELECT + " WHERE j.id = :id")
                .param("id", jobId)
                .query(JdbcExtractionStore::job)
                .single();
    }

    private static ExtractionJob job(ResultSet rs, int row) throws SQLException {
        return new ExtractionJob(
                rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("source_document_id", UUID.class),
                rs.getInt("source_version"),
                rs.getString("source_text_sha256"),
                rs.getString("prompt_version"),
                rs.getString("prompt_sha256"),
                rs.getString("provider"),
                rs.getString("model"),
                ExtractionStatus.parse(rs.getString("status")).orElseThrow(),
                rs.getInt("proposal_count"),
                rs.getInt("rejected_count"),
                textArray(rs.getArray("rejection_codes")),
                rs.getString("failure_code"),
                rs.getObject("requested_by", UUID.class),
                rs.getString("requested_by_name"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("started_at")),
                instant(rs.getTimestamp("finished_at")));
    }

    private static TaskProposal proposal(ResultSet rs, int row) throws SQLException {
        return new TaskProposal(
                rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("extraction_job_id", UUID.class),
                rs.getString("status"),
                TaskKind.parse(rs.getString("kind")).orElseThrow(),
                rs.getString("title"),
                rs.getString("instructions"),
                TaskAudience.parse(rs.getString("audience")).orElseThrow(),
                rs.getObject("due_in_days", Integer.class),
                Confidence.parse(rs.getString("confidence")).orElseThrow(),
                rs.getObject("source_document_id", UUID.class),
                rs.getInt("source_version"),
                rs.getString("source_text_sha256"),
                rs.getInt("span_start"),
                rs.getInt("span_end"),
                instant(rs.getTimestamp("created_at")),
                review(rs));
    }

    private static ProposalReview review(ResultSet rs) throws SQLException {
        UUID reviewer = rs.getObject("reviewed_by", UUID.class);
        if (reviewer == null) {
            return null;
        }
        String approvedKind = rs.getString("approved_kind");
        ProposalReview.ApprovedTask approved = approvedKind == null ? null : new ProposalReview.ApprovedTask(
                TaskKind.parse(approvedKind).orElseThrow(),
                rs.getString("approved_title"),
                rs.getString("approved_instructions"),
                TaskAudience.parse(rs.getString("approved_audience")).orElseThrow(),
                rs.getDate("approved_due_date").toLocalDate(),
                date(rs.getDate("proposed_due_date")));
        return new ProposalReview(reviewer, rs.getString("reviewed_by_name"), instant(rs.getTimestamp("reviewed_at")),
                rs.getString("decision_reason"), textArray(rs.getArray("edited_fields")),
                rs.getObject("superseded_by_version", Integer.class), approved, rs.getObject("task_id", UUID.class));
    }

    private static LocalDate date(java.sql.Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static List<String> textArray(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }
}
