package org.carebridge.api.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.carebridge.api.careplan.CarePlanTask;
import org.carebridge.api.careplan.JdbcCarePlanStore;
import org.carebridge.api.careplan.PlanPublication;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.identity.DemoSeedImporter;
import org.carebridge.api.testsupport.PostgresForTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.transaction.support.TransactionTemplate;

/** V10 schema rules and {@link JdbcPlanSummaryStore} on PostgreSQL, on top of the demo seed. */
class PlanSummaryStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcCarePlanStore plans;
    private static JdbcPlanSummaryStore store;
    private static TransactionTemplate transactions;
    private static final EducationLibrary LIBRARY = new EducationLibrary();
    private static final SnippetRetriever RETRIEVER = new SnippetRetriever(LIBRARY);

    private static UUID caseId;
    private static UUID unitId;
    private static UUID coordinator;
    private static UUID reviewer;
    private static LocalDate discharge;

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource()));
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(), transactions, CLOCK)
                .importFile(SEED, "local-demo-password");
        var json = JsonMapper.builder().findAndAddModules().build();
        plans = new JdbcCarePlanStore(jdbc, json);
        store = new JdbcPlanSummaryStore(jdbc, json);
        caseId = jdbc.sql("SELECT id FROM discharge_cases WHERE reference = 'DEMO-CASE-008'").query(UUID.class).single();
        unitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(UUID.class).single();
        discharge = jdbc.sql("SELECT discharge_date FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(java.sql.Date.class).single().toLocalDate();
        coordinator = member("coordinator");
        reviewer = member("reviewer");
    }

    private static UUID member(String role) {
        return jdbc.sql("SELECT user_id FROM case_assignments WHERE case_id = :id AND role = :role")
                .param("id", caseId).param("role", role).query(UUID.class).list().get(0);
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    private static <T> T tx(Supplier<T> call) {
        return transactions.execute(status -> call.get());
    }

    /** Adds a task and publishes the plan; returns the new publication. */
    private static PlanPublication publishWith(String title) {
        tx(() -> plans.createTask(caseId, unitId, new TaskContent(TaskKind.MEDICATION_REVIEW, title,
                "Bring the medicine list.", TaskAudience.PATIENT, discharge.plusDays(5), coordinator,
                TaskStatus.TODO, null), coordinator));
        return tx(() -> plans.publish(caseId, reviewer, plan -> plan.tasks().stream()
                .filter(t -> t.content().status() != TaskStatus.CANCELLED)
                .map(PlanSummaryStoreIT::published)
                .toList()));
    }

    private static PublishedTask published(CarePlanTask t) {
        TaskContent c = t.content();
        return new PublishedTask(t.id(), t.version(), c.kind().code(), c.title(), c.instructions(),
                c.audience().code(), c.dueDate(), c.status().code(), c.assigneeId(), t.assigneeName(), c.sha256());
    }

    private static PlanSummaryStore.NewSummary summaryOf(PlanPublication publication, String provider) {
        List<SnippetRetriever.Retrieved> retrieved = RETRIEVER.retrieve(publication.tasks());
        SummaryOutput output = new MockSummaryProvider().summarize(
                new SummaryProvider.Request(SummaryPrompt.VERSION, "", publication.tasks(), retrieved));
        SummaryValidator.Result result = SummaryValidator.validate(output, publication.tasks(), retrieved);
        assertThat(result.refusals()).isEmpty();
        List<ResourceRef> resources = new ArrayList<>();
        retrieved.forEach(r -> resources.add(new ResourceRef(resources.size() + 1, r.snippet().id(),
                r.snippet().version(), r.snippet().sha256())));
        return new PlanSummaryStore.NewSummary(caseId, unitId, publication.planId(), publication.version(),
                publication.snapshotSha256(), SummaryPrompt.VERSION, SummaryPrompt.current().sha256(),
                EducationLibrary.VERSION, provider, "test-model", result.statements(),
                SummaryValidator.contentSha256(result.statements()), resources, coordinator);
    }

    @Test
    void storesADraftWithItsResourcesAndReusesIt() {
        PlanPublication publication = publishWith("Review medicines A");
        PlanSummaryStore.Result created = tx(() -> store.create(summaryOf(publication, "mock")));
        assertThat(created.outcome()).isEqualTo(PlanSummaryStore.Outcome.CREATED);
        PlanSummary s = created.summary();
        assertThat(s.status()).isEqualTo(PlanSummary.DRAFT);
        assertThat(s.publicationVersion()).isEqualTo(publication.version());
        assertThat(s.statements()).isNotEmpty();
        assertThat(SummaryValidator.contentSha256(s.statements())).isEqualTo(s.contentSha256());
        assertThat(s.resources()).extracting(ResourceRef::ref).containsExactly("EDU-MED-LIST@2");
        assertThat(s.resources().get(0).bodySha256()).isEqualTo(LIBRARY.find("EDU-MED-LIST@2").orElseThrow().sha256());
        assertThat(s.requestedByName()).isNotBlank();

        assertThat(tx(() -> store.create(summaryOf(publication, "mock"))).outcome())
                .isEqualTo(PlanSummaryStore.Outcome.REUSED);
        assertThat(store.reusable(caseId, publication.version(), SummaryPrompt.VERSION, EducationLibrary.VERSION,
                "mock")).map(PlanSummary::id).contains(s.id());
        assertThat(store.list(caseId)).first().extracting(PlanSummary::id).isEqualTo(s.id());
        assertThat(store.list(caseId).get(0).resources()).hasSize(1);
    }

    @Test
    void contentAndDecisionsAreImmutable() {
        PlanPublication publication = publishWith("Review medicines B");
        PlanSummary s = tx(() -> store.create(summaryOf(publication, "mock-b"))).summary();
        assertThatThrownBy(() -> jdbc.sql("UPDATE plan_summaries SET statements = '[]' WHERE id = :id")
                .param("id", s.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM plan_summaries WHERE id = :id").param("id", s.id()).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM plan_summary_resources WHERE summary_id = :id")
                .param("id", s.id()).update()).isInstanceOf(DataAccessException.class);
        // Only reviewers decide: a coordinator as reviewer breaks the composite foreign key.
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE plan_summaries SET status = 'accepted', reviewer_id = :who, decided_at = now() WHERE id = :id
                """).param("who", coordinator).param("id", s.id()).update()).isInstanceOf(DataAccessException.class);
        // A rejection needs its reason.
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE plan_summaries SET status = 'rejected', reviewer_id = :who, decided_at = now() WHERE id = :id
                """).param("who", reviewer).param("id", s.id()).update()).isInstanceOf(DataAccessException.class);

        PlanSummaryStore.Result rejected = tx(() -> store.reject(caseId, s.id(), "Too vague.", reviewer));
        assertThat(rejected.outcome()).isEqualTo(PlanSummaryStore.Outcome.DECIDED);
        assertThat(rejected.summary().rejectReason()).isEqualTo("Too vague.");
        assertThat(tx(() -> store.accept(caseId, s.id(), reviewer)).outcome())
                .isEqualTo(PlanSummaryStore.Outcome.ALREADY_DECIDED);
        assertThatThrownBy(() -> jdbc.sql("UPDATE plan_summaries SET status = 'draft', reviewer_id = NULL, "
                + "decided_at = NULL, reject_reason = NULL WHERE id = :id").param("id", s.id()).update())
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void acceptingSupersedesThePreviousAndStaleDraftsAreRefused() {
        PlanPublication first = publishWith("Review medicines C");
        PlanSummary one = tx(() -> store.create(summaryOf(first, "mock-c"))).summary();
        assertThat(tx(() -> store.accept(caseId, one.id(), reviewer)).summary().status())
                .isEqualTo(PlanSummary.ACCEPTED);

        PlanPublication second = publishWith("Review medicines D");
        // Written from the first publication, stored after the second: refused, nothing written.
        int before = store.list(caseId).size();
        assertThat(tx(() -> store.create(summaryOf(first, "mock-d"))).outcome())
                .isEqualTo(PlanSummaryStore.Outcome.STALE);
        assertThat(store.list(caseId)).hasSize(before);

        PlanSummary staleDraft = jdbcInsertDraftFor(first);
        assertThat(tx(() -> store.accept(caseId, staleDraft.id(), reviewer)).outcome())
                .isEqualTo(PlanSummaryStore.Outcome.STALE);

        PlanSummary two = tx(() -> store.create(summaryOf(second, "mock-c"))).summary();
        tx(() -> store.accept(caseId, two.id(), reviewer));
        PlanSummary oneNow = store.find(caseId, one.id()).orElseThrow();
        assertThat(oneNow.status()).isEqualTo(PlanSummary.SUPERSEDED);
        assertThat(oneNow.supersededBy()).isEqualTo(two.id());
        assertThat(oneNow.reviewerId()).isEqualTo(reviewer);
        assertThat(jdbc.sql("SELECT count(*) FROM plan_summaries WHERE case_id = :c AND status = 'accepted'")
                .param("c", caseId).query(Integer.class).single()).isEqualTo(1);
    }

    /** A draft of an older publication, as if it had been stored just before the plan was published again. */
    private static PlanSummary jdbcInsertDraftFor(PlanPublication publication) {
        PlanSummaryStore.NewSummary s = summaryOf(publication, "mock-old");
        UUID id = jdbc.sql("""
                INSERT INTO plan_summaries (case_id, care_unit_id, plan_id, publication_version, publication_sha256,
                    version, prompt_version, prompt_sha256, library_version, provider, model, statements,
                    statement_count, content_sha256, requested_by)
                VALUES (:case, :unit, :plan, :pub, :pubSha,
                    (SELECT coalesce(max(version), 0) + 1 FROM plan_summaries WHERE case_id = :case),
                    :prompt, :promptSha, :library, 'mock-old', 'm', '[{"text":"x","taskIds":[],"resourceIds":[]}]', 1,
                    :sha, :by)
                RETURNING id
                """)
                .param("case", caseId).param("unit", unitId).param("plan", s.planId())
                .param("pub", s.publicationVersion()).param("pubSha", s.publicationSha256())
                .param("prompt", s.promptVersion()).param("promptSha", s.promptSha256())
                .param("library", s.libraryVersion()).param("sha", s.contentSha256()).param("by", coordinator)
                .query(UUID.class).single();
        return store.find(caseId, id).orElseThrow();
    }

    @Test
    void concurrentRequestsStoreOneDraft() throws Exception {
        PlanPublication publication = publishWith("Review medicines E");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<PlanSummaryStore.Outcome>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return tx(() -> store.create(summaryOf(publication, "mock-race"))).outcome();
                }));
            }
            go.countDown();
            List<PlanSummaryStore.Outcome> outcomes = new ArrayList<>();
            for (Future<PlanSummaryStore.Outcome> f : results) {
                outcomes.add(f.get());
            }
            assertThat(outcomes).filteredOn(o -> o == PlanSummaryStore.Outcome.CREATED).hasSize(1);
            assertThat(outcomes).filteredOn(o -> o == PlanSummaryStore.Outcome.REUSED).hasSize(threads - 1);
        } finally {
            pool.shutdownNow();
        }
        List<Integer> versions = jdbc.sql("SELECT version FROM plan_summaries WHERE case_id = :c ORDER BY version")
                .param("c", caseId).query(Integer.class).list();
        for (int i = 0; i < versions.size(); i++) {
            assertThat(versions.get(i)).isEqualTo(i + 1);
        }
    }
}
