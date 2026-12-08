package org.carebridge.api.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.documents.DocumentKind;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.documents.JdbcDocumentStore;
import org.carebridge.api.documents.NewVersion;
import org.carebridge.api.documents.NoteTextExtractor;
import org.carebridge.api.documents.SourceDocument;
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

/** V7 schema rules and {@link JdbcExtractionStore} on PostgreSQL, on top of the demo seed. */
class ExtractionStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);
    private static final String TEXT = "SYNTHETIC note\nBook a follow-up appointment within 7 days.\n";

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcExtractionStore store;
    private static JdbcDocumentStore documents;
    private static TransactionTemplate transactions;

    private static UUID caseId;
    private static UUID unitId;
    private static UUID coordinator;

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource()));
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(), transactions, CLOCK)
                .importFile(SEED, "local-demo-password");
        store = new JdbcExtractionStore(jdbc);
        documents = new JdbcDocumentStore(jdbc);
        caseId = jdbc.sql("SELECT id FROM discharge_cases WHERE reference = 'DEMO-CASE-008'").query(UUID.class).single();
        unitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(UUID.class).single();
        coordinator = jdbc.sql("SELECT user_id FROM case_assignments WHERE case_id = :id AND role = 'coordinator'")
                .param("id", caseId).query(UUID.class).list().get(0);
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

    private static ExtractedNote note(String text) {
        return NoteTextExtractor.read("text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    private static SourceDocument newDocument(String text) {
        return tx(() -> documents.create(caseId, unitId, DocumentKind.DISCHARGE_SUMMARY, "Discharge summary",
                new NewVersion("summary.txt", note(text)), coordinator));
    }

    private static ExtractionStore.NewJob newJob(SourceDocument document, String provider) {
        ExtractionPrompt prompt = ExtractionPrompt.current();
        return new ExtractionStore.NewJob(caseId, unitId, document.id(), 1, document.current().textSha256(),
                prompt.version(), prompt.sha256(), provider, "test-model", coordinator);
    }

    private static int planRevision() {
        return jdbc.sql("SELECT coalesce(max(revision), 0) FROM care_plans WHERE case_id = :case")
                .param("case", caseId).query(Integer.class).single();
    }

    @Test
    void storesPendingProposalsWithoutTouchingThePlan() {
        SourceDocument document = newDocument(TEXT);
        int revisionBefore = planRevision();
        ExtractionJob job = tx(() -> store.createJob(newJob(document, "mock"))).job();
        assertThat(job.status()).isEqualTo(ExtractionStatus.QUEUED);
        assertThat(job.requestedByName()).isNotBlank();
        assertThat(store.markRunning(job.id())).isTrue();
        assertThat(store.markRunning(job.id())).isFalse();

        SourceSpanValidator.ValidProposal proposal = new SourceSpanValidator.ValidProposal(
                TaskKind.FOLLOW_UP_APPOINTMENT, "Book follow-up appointment", "", TaskAudience.PATIENT, 7, 15, 58,
                Confidence.HIGH);
        ExtractionJob done = tx(() -> store.complete(job.id(), List.of(proposal),
                List.of(new SourceSpanValidator.Rejection(1, SourceSpanValidator.QUOTE_MISMATCH))));

        assertThat(done.status()).isEqualTo(ExtractionStatus.SUCCEEDED);
        assertThat(done.proposalCount()).isEqualTo(1);
        assertThat(done.rejectionCodes()).containsExactly("1:quote_mismatch");
        assertThat(done.finishedAt()).isNotNull();
        assertThat(store.proposals(caseId, "pending", document.id())).singleElement().satisfies(p -> {
            assertThat(p.jobId()).isEqualTo(job.id());
            assertThat(p.sourceTextSha256()).isEqualTo(document.current().textSha256());
            assertThat(p.spanStart()).isEqualTo(15);
            assertThat(p.confidence()).isEqualTo(Confidence.HIGH);
        });
        assertThat(store.proposals(caseId, "accepted", null)).isEmpty();
        assertThat(store.jobs(caseId)).extracting(ExtractionJob::id).contains(job.id());
        assertThat(planRevision()).isEqualTo(revisionBefore);
        assertThat(jdbc.sql("SELECT count(*) FROM care_plan_tasks WHERE proposal_id IS NOT NULL")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void concurrentStartsAgreeOnOneLiveJobAndAFailedJobCanBeRetried() throws Exception {
        SourceDocument document = newDocument("SYNTHETIC race note\nTeach the exercise sheet.\n");
        int starters = 8;
        ExecutorService pool = Executors.newFixedThreadPool(starters);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ExtractionStore.Started>> results = new ArrayList<>();
        for (int i = 0; i < starters; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return tx(() -> store.createJob(newJob(document, "mock")));
            }));
        }
        go.countDown();
        List<ExtractionStore.Started> started = new ArrayList<>();
        for (Future<ExtractionStore.Started> result : results) {
            started.add(result.get());
        }
        pool.shutdown();

        assertThat(started).filteredOn(ExtractionStore.Started::created).hasSize(1);
        assertThat(started).extracting(s -> s.job().id()).containsOnly(started.get(0).job().id());

        UUID first = started.get(0).job().id();
        ExtractionJob failed = tx(() -> store.fail(first, "model_unavailable"));
        assertThat(failed.status()).isEqualTo(ExtractionStatus.FAILED);
        assertThat(failed.startedAt()).isNotNull();
        assertThatThrownBy(() -> tx(() -> store.fail(first, "model_unavailable")))
                .isInstanceOf(IllegalStateException.class);

        ExtractionStore.Started retry = tx(() -> store.createJob(newJob(document, "mock")));
        assertThat(retry.created()).isTrue();
        assertThat(retry.job().id()).isNotEqualTo(first);
        // The live job of a document is never handed out under another case.
        UUID otherCase = jdbc.sql("SELECT id FROM discharge_cases WHERE id <> :id AND care_unit_id = :unit LIMIT 1")
                .param("id", caseId).param("unit", unitId).query(UUID.class).single();
        ExtractionStore.NewJob base = newJob(document, "mock");
        assertThatThrownBy(() -> tx(() -> store.createJob(new ExtractionStore.NewJob(otherCase, unitId,
                base.documentId(), 1, base.sourceTextSha256(), base.promptVersion(), base.promptSha256(), "mock",
                "m", coordinator)))).isInstanceOf(DataAccessException.class);
        // Another provider over the same version is a separate run.
        assertThat(tx(() -> store.createJob(newJob(document, "local-model"))).created()).isTrue();
    }

    @Test
    void theSchemaRefusesBackwardMovesForeignSpansAndCatchAllProposals() {
        SourceDocument document = newDocument("SYNTHETIC schema note\nArrange a wheelchair.\n");
        ExtractionJob job = tx(() -> store.createJob(newJob(document, "mock"))).job();
        UUID id = job.id();

        // Status only moves forward; identity is fixed; rows stay.
        assertThatThrownBy(() -> jdbc.sql("UPDATE extraction_jobs SET status = 'succeeded', started_at = now(), "
                + "finished_at = now() WHERE id = :id").param("id", id).update())
                .isInstanceOf(DataAccessException.class);
        store.markRunning(id);
        assertThatThrownBy(() -> jdbc.sql("UPDATE extraction_jobs SET status = 'queued', started_at = NULL "
                + "WHERE id = :id").param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE extraction_jobs SET model = 'other' WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM extraction_jobs WHERE id = :id").param("id", id).update())
                .isInstanceOf(DataAccessException.class);
        // A failure needs a code; a success with counts must list one code per rejection.
        assertThatThrownBy(() -> jdbc.sql("UPDATE extraction_jobs SET status = 'failed', finished_at = now() "
                + "WHERE id = :id").param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE extraction_jobs SET status = 'succeeded', finished_at = now(), "
                + "rejected_count = 2 WHERE id = :id").param("id", id).update()).isInstanceOf(DataAccessException.class);

        SourceSpanValidator.ValidProposal other = new SourceSpanValidator.ValidProposal(TaskKind.OTHER, "Something",
                "", TaskAudience.PATIENT, null, 22, 43, Confidence.LOW);
        assertThatThrownBy(() -> tx(() -> store.complete(id, List.of(other), List.of())))
                .isInstanceOf(DataAccessException.class);
        SourceSpanValidator.ValidProposal padded = new SourceSpanValidator.ValidProposal(TaskKind.EQUIPMENT,
                " Wheelchair", "", TaskAudience.PATIENT, null, 22, 43, Confidence.LOW);
        assertThatThrownBy(() -> tx(() -> store.complete(id, List.of(padded), List.of())))
                .isInstanceOf(DataAccessException.class);
        assertThat(store.job(caseId, id)).hasValueSatisfying(j ->
                assertThat(j.status()).isEqualTo(ExtractionStatus.RUNNING));

        // A job must point at a version of a document of the same case.
        UUID otherCase = jdbc.sql("SELECT id FROM discharge_cases WHERE id <> :id AND care_unit_id = :unit LIMIT 1")
                .param("id", caseId).param("unit", unitId).query(UUID.class).single();
        ExtractionPrompt prompt = ExtractionPrompt.current();
        assertThatThrownBy(() -> tx(() -> store.createJob(new ExtractionStore.NewJob(otherCase, unitId, document.id(),
                1, document.current().textSha256(), prompt.version(), prompt.sha256(), "fk-check", "m", coordinator))))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> tx(() -> store.createJob(new ExtractionStore.NewJob(caseId, unitId, document.id(),
                2, document.current().textSha256(), prompt.version(), prompt.sha256(), "fk-check", "m", coordinator))))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> tx(() -> store.createJob(new ExtractionStore.NewJob(caseId, unitId, document.id(),
                1, document.current().textSha256(), "Extract v1", prompt.sha256(), "mock2", "m", coordinator))))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void coordinatorsMayRequestProposalsAndReviewersMayNot() {
        List<String> rows = jdbc.sql("SELECT role || ' ' || scope FROM role_permissions "
                        + "WHERE permission = 'proposal.request' ORDER BY role")
                .query(String.class).list();
        assertThat(rows).containsExactly("coordinator unit");
    }
}
