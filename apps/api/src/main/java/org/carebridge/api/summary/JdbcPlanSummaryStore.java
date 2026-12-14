package org.carebridge.api.summary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** PostgreSQL-backed {@link PlanSummaryStore}; the V10 triggers keep content and decisions immutable. */
@Repository
@ConditionalOnProperty(name = "carebridge.summaries.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcPlanSummaryStore implements PlanSummaryStore {

    private static final TypeReference<List<SummaryStatement>> STATEMENTS = new TypeReference<>() {
    };

    private static final String SELECT = """
            SELECT s.id, s.case_id, s.plan_id, s.publication_version, s.publication_sha256, s.version,
                   s.prompt_version, s.prompt_sha256, s.library_version, s.provider, s.model,
                   s.statements::text AS statements, s.content_sha256, s.status, s.requested_by,
                   ru.display_name AS requested_by_name, s.created_at, s.reviewer_id,
                   vu.display_name AS reviewer_name, s.decided_at, s.reject_reason, s.superseded_by,
                   s.superseded_at
              FROM plan_summaries s
              JOIN users ru ON ru.id = s.requested_by
              LEFT JOIN users vu ON vu.id = s.reviewer_id
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcPlanSummaryStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlanSummary> reusable(UUID caseId, int publicationVersion, String promptVersion,
            String libraryVersion, String provider) {
        return jdbc.sql(SELECT + """
                 WHERE s.case_id = :case AND s.publication_version = :pub AND s.prompt_version = :prompt
                   AND s.library_version = :library AND s.provider = :provider AND s.status IN ('draft', 'accepted')
                 ORDER BY s.version DESC LIMIT 1
                """)
                .param("case", caseId)
                .param("pub", publicationVersion)
                .param("prompt", promptVersion)
                .param("library", libraryVersion)
                .param("provider", provider)
                .query(this::row)
                .optional()
                .map(this::withResources);
    }

    @Override
    @Transactional
    public Result create(NewSummary s) {
        if (!lockPlanAt(s.planId(), s.publicationVersion())) {
            return new Result(Outcome.STALE, null);
        }
        Optional<PlanSummary> existing = reusable(s.caseId(), s.publicationVersion(), s.promptVersion(),
                s.libraryVersion(), s.provider());
        if (existing.isPresent()) {
            return new Result(Outcome.REUSED, existing.get());
        }
        int version = jdbc.sql("SELECT coalesce(max(version), 0) + 1 FROM plan_summaries WHERE case_id = :case")
                .param("case", s.caseId())
                .query(Integer.class)
                .single();
        String statements;
        try {
            statements = json.writeValueAsString(s.statements());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("statements could not be serialized", e);
        }
        UUID id = jdbc.sql("""
                INSERT INTO plan_summaries
                    (case_id, care_unit_id, plan_id, publication_version, publication_sha256, version,
                     prompt_version, prompt_sha256, library_version, provider, model, statements,
                     statement_count, content_sha256, requested_by)
                VALUES (:case, :unit, :plan, :pub, :pubSha, :version, :prompt, :promptSha, :library, :provider,
                        :model, CAST(:statements AS jsonb), :count, :sha, :requestedBy)
                RETURNING id
                """)
                .param("case", s.caseId())
                .param("unit", s.careUnitId())
                .param("plan", s.planId())
                .param("pub", s.publicationVersion())
                .param("pubSha", s.publicationSha256())
                .param("version", version)
                .param("prompt", s.promptVersion())
                .param("promptSha", s.promptSha256())
                .param("library", s.libraryVersion())
                .param("provider", s.provider())
                .param("model", s.model())
                .param("statements", statements)
                .param("count", s.statements().size())
                .param("sha", s.contentSha256())
                .param("requestedBy", s.requestedBy())
                .query(UUID.class)
                .single();
        for (ResourceRef r : s.resources()) {
            jdbc.sql("""
                    INSERT INTO plan_summary_resources
                        (summary_id, case_id, position, resource_id, resource_version, body_sha256)
                    VALUES (:summary, :case, :position, :resource, :version, :sha)
                    """)
                    .param("summary", id)
                    .param("case", s.caseId())
                    .param("position", r.position())
                    .param("resource", r.resourceId())
                    .param("version", r.resourceVersion())
                    .param("sha", r.bodySha256())
                    .update();
        }
        return new Result(Outcome.CREATED, find(s.caseId(), id).orElseThrow());
    }

    @Override
    @Transactional(readOnly = true)
    public List<PlanSummary> list(UUID caseId) {
        List<PlanSummary> rows = jdbc.sql(SELECT + " WHERE s.case_id = :case ORDER BY s.version DESC")
                .param("case", caseId)
                .query(this::row)
                .list();
        if (rows.isEmpty()) {
            return rows;
        }
        Map<UUID, List<ResourceRef>> resources = jdbc.sql("""
                SELECT summary_id, position, resource_id, resource_version, body_sha256
                  FROM plan_summary_resources WHERE case_id = :case ORDER BY summary_id, position
                """)
                .param("case", caseId)
                .query((rs, n) -> Map.entry(rs.getObject("summary_id", UUID.class), resource(rs)))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return rows.stream().map(r -> with(r, resources.getOrDefault(r.id(), List.of()))).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PlanSummary> find(UUID caseId, UUID summaryId) {
        return jdbc.sql(SELECT + " WHERE s.case_id = :case AND s.id = :id")
                .param("case", caseId)
                .param("id", summaryId)
                .query(this::row)
                .optional()
                .map(this::withResources);
    }

    @Override
    @Transactional
    public Result accept(UUID caseId, UUID summaryId, UUID reviewerId) {
        Optional<PlanSummary> found = find(caseId, summaryId);
        if (found.isEmpty()) {
            throw new SummaryNotFoundException();
        }
        // Plan row first, as publication and generation do, then the summary row.
        boolean current = lockPlanAt(found.get().planId(), found.get().publicationVersion());
        PlanSummary locked = lockSummary(caseId, summaryId);
        if (!locked.isDraft()) {
            return new Result(Outcome.ALREADY_DECIDED, locked);
        }
        if (!current) {
            return new Result(Outcome.STALE, locked);
        }
        jdbc.sql("""
                UPDATE plan_summaries SET status = 'superseded', superseded_by = :id, superseded_at = now()
                 WHERE case_id = :case AND status = 'accepted'
                """)
                .param("id", summaryId)
                .param("case", caseId)
                .update();
        jdbc.sql("""
                UPDATE plan_summaries SET status = 'accepted', reviewer_id = :reviewer, decided_at = now()
                 WHERE id = :id AND status = 'draft'
                """)
                .param("reviewer", reviewerId)
                .param("id", summaryId)
                .update();
        return new Result(Outcome.DECIDED, find(caseId, summaryId).orElseThrow());
    }

    @Override
    @Transactional
    public Result reject(UUID caseId, UUID summaryId, String reason, UUID reviewerId) {
        PlanSummary locked = lockSummary(caseId, summaryId);
        if (!locked.isDraft()) {
            return new Result(Outcome.ALREADY_DECIDED, locked);
        }
        jdbc.sql("""
                UPDATE plan_summaries SET status = 'rejected', reviewer_id = :reviewer, decided_at = now(),
                       reject_reason = :reason
                 WHERE id = :id AND status = 'draft'
                """)
                .param("reviewer", reviewerId)
                .param("reason", reason)
                .param("id", summaryId)
                .update();
        return new Result(Outcome.DECIDED, find(caseId, summaryId).orElseThrow());
    }

    /** Locks the plan row; true when its latest publication is still {@code publicationVersion}. */
    private boolean lockPlanAt(UUID planId, int publicationVersion) {
        Integer published = jdbc.sql("SELECT published_version FROM care_plans WHERE id = :plan FOR UPDATE")
                .param("plan", planId)
                .query((rs, n) -> rs.getObject("published_version", Integer.class))
                .optional()
                .orElse(null);
        return published != null && published == publicationVersion;
    }

    private PlanSummary lockSummary(UUID caseId, UUID summaryId) {
        jdbc.sql("SELECT id FROM plan_summaries WHERE case_id = :case AND id = :id FOR UPDATE")
                .param("case", caseId)
                .param("id", summaryId)
                .query(UUID.class)
                .optional()
                .orElseThrow(SummaryNotFoundException::new);
        return find(caseId, summaryId).orElseThrow();
    }

    private PlanSummary withResources(PlanSummary s) {
        return with(s, jdbc.sql("""
                SELECT position, resource_id, resource_version, body_sha256
                  FROM plan_summary_resources WHERE summary_id = :id ORDER BY position
                """)
                .param("id", s.id())
                .query((rs, n) -> resource(rs))
                .list());
    }

    private static PlanSummary with(PlanSummary s, List<ResourceRef> resources) {
        return new PlanSummary(s.id(), s.caseId(), s.planId(), s.publicationVersion(), s.publicationSha256(),
                s.version(), s.promptVersion(), s.promptSha256(), s.libraryVersion(), s.provider(), s.model(),
                s.statements(), s.contentSha256(), resources, s.status(), s.requestedBy(), s.requestedByName(),
                s.createdAt(), s.reviewerId(), s.reviewerName(), s.decidedAt(), s.rejectReason(), s.supersededBy(),
                s.supersededAt());
    }

    private static ResourceRef resource(ResultSet rs) throws SQLException {
        return new ResourceRef(rs.getInt("position"), rs.getString("resource_id"), rs.getInt("resource_version"),
                rs.getString("body_sha256"));
    }

    private PlanSummary row(ResultSet rs, int n) throws SQLException {
        List<SummaryStatement> statements;
        try {
            statements = json.readValue(rs.getString("statements"), STATEMENTS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored summary could not be read", e);
        }
        return new PlanSummary(
                rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("plan_id", UUID.class),
                rs.getInt("publication_version"),
                rs.getString("publication_sha256"),
                rs.getInt("version"),
                rs.getString("prompt_version"),
                rs.getString("prompt_sha256"),
                rs.getString("library_version"),
                rs.getString("provider"),
                rs.getString("model"),
                statements,
                rs.getString("content_sha256"),
                List.of(),
                rs.getString("status"),
                rs.getObject("requested_by", UUID.class),
                rs.getString("requested_by_name"),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("reviewer_id", UUID.class),
                rs.getString("reviewer_name"),
                instant(rs.getTimestamp("decided_at")),
                rs.getString("reject_reason"),
                rs.getObject("superseded_by", UUID.class),
                instant(rs.getTimestamp("superseded_at")));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
