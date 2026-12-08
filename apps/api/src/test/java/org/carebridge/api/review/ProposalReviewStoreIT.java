package org.carebridge.api.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.documents.DocumentKind;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.documents.JdbcDocumentStore;
import org.carebridge.api.documents.NewVersion;
import org.carebridge.api.documents.NoteTextExtractor;
import org.carebridge.api.documents.SourceDocument;
import org.carebridge.api.extraction.Confidence;
import org.carebridge.api.extraction.ExtractionPrompt;
import org.carebridge.api.extraction.ExtractionStore;
import org.carebridge.api.extraction.JdbcExtractionStore;
import org.carebridge.api.extraction.SourceSpanValidator;
import org.carebridge.api.extraction.TaskProposal;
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

/** V8 schema rules and {@link JdbcProposalReviewStore} on PostgreSQL, on top of the demo seed. */
class ProposalReviewStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);
    private static final String TEXT = "SYNTHETIC note\nBook a follow-up appointment within 7 days.\n"
            + "Arrange a walking frame.\n";

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcExtractionStore proposals;
    private static JdbcProposalReviewStore store;
    private static JdbcDocumentStore documents;
    private static TransactionTemplate transactions;

    private static UUID caseId;
    private static UUID unitId;
    private static UUID coordinator;
    private static UUID reviewer;

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource()));
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(), transactions, CLOCK)
                .importFile(SEED, "local-demo-password");
        proposals = new JdbcExtractionStore(jdbc);
        store = new JdbcProposalReviewStore(jdbc, proposals);
        documents = new JdbcDocumentStore(jdbc);
        caseId = jdbc.sql("SELECT id FROM discharge_cases WHERE reference = 'DEMO-CASE-008'").query(UUID.class).single();
        unitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(UUID.class).single();
        coordinator = assigned("coordinator");
        reviewer = assigned("reviewer");
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    private static UUID assigned(String role) {
        return jdbc.sql("SELECT user_id FROM case_assignments WHERE case_id = :id AND role = :role")
                .param("id", caseId).param("role", role).query(UUID.class).list().get(0);
    }

    /**
     * Store calls run in their own transaction, like the {@code @Transactional} proxy would. The
     * store is not a Spring bean here, so each call is wrapped explicitly.
     */
    private static <T> T tx(Supplier<T> call) {
        return transactions.execute(status -> call.get());
    }

    private static ExtractedNote note(String text) {
        return NoteTextExtractor.read("text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    /** A new note with two pending proposals (follow-up due in 7 days, frame with no timing). */
    private static SourceDocument withProposals() {
        SourceDocument document = tx(() -> documents.create(caseId, unitId, DocumentKind.DISCHARGE_SUMMARY,
                "Discharge summary", new NewVersion("summary.txt", note(TEXT)), coordinator));
        ExtractionPrompt prompt = ExtractionPrompt.current();
        UUID job = tx(() -> proposals.createJob(new ExtractionStore.NewJob(caseId, unitId, document.id(), 1,
                document.current().textSha256(), prompt.version(), prompt.sha256(), "mock", "test-model",
                coordinator))).job().id();
        proposals.markRunning(job);
        tx(() -> proposals.complete(job, List.of(
                new SourceSpanValidator.ValidProposal(TaskKind.FOLLOW_UP_APPOINTMENT, "Book follow-up appointment", "",
                        TaskAudience.PATIENT, 7, 15, 58, Confidence.HIGH),
                new SourceSpanValidator.ValidProposal(TaskKind.EQUIPMENT, "Arrange a walking frame", "",
                        TaskAudience.PATIENT, null, 59, 83, Confidence.MEDIUM)), List.of()));
        return document;
    }

    private static List<TaskProposal> pending(SourceDocument document) {
        return proposals.proposals(caseId, TaskProposal.PENDING, document.id());
    }

    private static ProposalReviewStore.Approval approval(String title, List<String> edited) {
        return new ProposalReviewStore.Approval(new TaskContent(TaskKind.FOLLOW_UP_APPOINTMENT, title, "",
                TaskAudience.PATIENT, LocalDate.of(2026, 3, 18), null, TaskStatus.TODO, null),
                LocalDate.of(2026, 3, 11), edited);
    }

    private static int planRevision() {
        return jdbc.sql("SELECT revision FROM care_plans WHERE case_id = :case").param("case", caseId)
                .query(Integer.class).single();
    }

    @Test
    void acceptWritesTaskEventAndDecisionTogether() {
        SourceDocument document = withProposals();
        TaskProposal proposal = pending(document).get(0);
        int before = planRevision();

        ProposalReviewStore.Result result = tx(() -> store.accept(caseId, unitId, proposal.id(),
                approval("Book follow-up at the falls clinic", List.of("title", "dueDate")), reviewer));

        assertThat(result.outcome()).isEqualTo(ProposalReviewStore.Outcome.DECIDED);
        assertThat(result.planRevision()).isEqualTo(before + 1).isEqualTo(planRevision());
        TaskProposal decided = result.proposal();
        assertThat(decided.status()).isEqualTo(TaskProposal.EDITED);
        assertThat(decided.title()).isEqualTo("Book follow-up appointment");
        assertThat(decided.review().reviewedBy()).isEqualTo(reviewer);
        assertThat(decided.review().reviewedByName()).isNotBlank();
        assertThat(decided.review().taskId()).isEqualTo(result.taskId());
        assertThat(decided.review().editedFields()).containsExactly("title", "dueDate");
        assertThat(decided.review().approved().title()).isEqualTo("Book follow-up at the falls clinic");
        assertThat(decided.review().approved().proposedDueDate()).isEqualTo(LocalDate.of(2026, 3, 11));

        assertThat(jdbc.sql("SELECT origin || ':' || proposal_id || ':' || created_by FROM care_plan_tasks "
                + "WHERE id = :id").param("id", result.taskId()).query(String.class).single())
                .isEqualTo("proposal:" + proposal.id() + ":" + reviewer);
        assertThat(jdbc.sql("SELECT type || ':' || array_to_string(changed_fields, ',') || ':' || plan_revision "
                + "|| ':' || (before_sha256 IS NULL) FROM care_plan_events WHERE task_id = :id")
                .param("id", result.taskId()).query(String.class).single())
                .isEqualTo("task_from_proposal:title,dueDate:" + (before + 1) + ":true");

        // Decided once, by anyone, through any path.
        assertThat(tx(() -> store.reject(caseId, proposal.id(), "late", reviewer)).outcome())
                .isEqualTo(ProposalReviewStore.Outcome.ALREADY_DECIDED);
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET status = 'rejected', decision_reason = 'x', "
                + "approved_kind = NULL, approved_title = NULL, approved_instructions = NULL, approved_audience = NULL, "
                + "approved_due_date = NULL, proposed_due_date = NULL, edited_fields = '{}' WHERE id = :id")
                .param("id", proposal.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM task_proposals WHERE id = :id").param("id", proposal.id())
                .update()).isInstanceOf(DataAccessException.class);
        assertThat(planRevision()).isEqualTo(before + 1);
    }

    @Test
    void concurrentDecisionsAgreeOnOneOutcomeAndOneTask() throws Exception {
        SourceDocument document = withProposals();
        TaskProposal proposal = pending(document).get(0);
        int before = planRevision();
        int reviewers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(reviewers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ProposalReviewStore.Result>> futures = new ArrayList<>();
        for (int i = 0; i < reviewers; i++) {
            boolean accept = i % 2 == 0;
            futures.add(pool.submit(() -> {
                go.await();
                return tx(() -> accept
                        ? store.accept(caseId, unitId, proposal.id(), approval("Book follow-up appointment",
                                List.of()), reviewer)
                        : store.reject(caseId, proposal.id(), "Not needed", reviewer));
            }));
        }
        go.countDown();
        List<ProposalReviewStore.Result> results = new ArrayList<>();
        for (Future<ProposalReviewStore.Result> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();

        assertThat(results).filteredOn(r -> r.outcome() == ProposalReviewStore.Outcome.DECIDED).hasSize(1);
        assertThat(results).filteredOn(r -> r.outcome() == ProposalReviewStore.Outcome.ALREADY_DECIDED)
                .hasSize(reviewers - 1);
        String status = results.get(0).proposal().status();
        assertThat(results).extracting(r -> r.proposal().status()).containsOnly(status);
        int tasks = jdbc.sql("SELECT count(*) FROM care_plan_tasks WHERE proposal_id = :id")
                .param("id", proposal.id()).query(Integer.class).single();
        assertThat(tasks).isEqualTo(status.equals(TaskProposal.ACCEPTED) ? 1 : 0);
        assertThat(planRevision()).isEqualTo(before + tasks);
    }

    @Test
    void aNewNoteVersionSupersedesInsteadOfDeciding() {
        SourceDocument document = withProposals();
        List<TaskProposal> open = pending(document);
        int before = planRevision();
        tx(() -> documents.addVersion(document.id(), 1, new NewVersion("summary.txt",
                note(TEXT + "Teach the exercise sheet.\n")), coordinator));

        ProposalReviewStore.Result result = tx(() -> store.accept(caseId, unitId, open.get(0).id(),
                approval("Book follow-up appointment", List.of()), reviewer));
        assertThat(result.outcome()).isEqualTo(ProposalReviewStore.Outcome.SOURCE_CHANGED);
        assertThat(result.proposal().status()).isEqualTo(TaskProposal.SUPERSEDED);
        assertThat(result.proposal().review().supersededByVersion()).isEqualTo(2);
        assertThat(result.taskId()).isNull();
        assertThat(planRevision()).isEqualTo(before);

        assertThat(tx(() -> store.supersedeStale(caseId, reviewer))).isEqualTo(1);
        assertThat(tx(() -> store.supersedeStale(caseId, reviewer))).isZero();
        assertThat(proposals.proposals(caseId, TaskProposal.SUPERSEDED, document.id())).hasSize(2);
    }

    @Test
    void theQueueGroupsPendingProposalsPerNoteVersionInsideTheScope() {
        SourceDocument document = withProposals();
        CaseScope mine = CaseScope.careTeam(reviewer, Set.of(unitId));

        ProposalReviewStore.QueueEntry entry = entryFor(tx(() -> store.queue(mine, 200)), document);
        assertThat(entry).isNotNull();
        assertThat(entry.caseId()).isEqualTo(caseId);
        assertThat(entry.caseReference()).isEqualTo("DEMO-CASE-008");
        assertThat(entry.documentTitle()).isEqualTo("Discharge summary");
        assertThat(entry.pending()).isEqualTo(2);
        assertThat(entry.sourceVersion()).isEqualTo(1).isEqualTo(entry.currentVersion());

        // Same unit but not on the care team, or the right person in another unit: nothing.
        assertThat(entryFor(tx(() -> store.queue(CaseScope.careTeam(UUID.randomUUID(), Set.of(unitId)), 200)),
                document)).isNull();
        assertThat(entryFor(tx(() -> store.queue(CaseScope.careTeam(reviewer, Set.of(UUID.randomUUID())), 200)),
                document)).isNull();
        assertThat(tx(() -> store.queue(CaseScope.none(reviewer), 200))).isEmpty();

        TaskProposal first = pending(document).get(0);
        tx(() -> store.reject(caseId, first.id(), "Not needed", reviewer));
        assertThat(entryFor(tx(() -> store.queue(mine, 200)), document).pending()).isEqualTo(1);
        assertThat(tx(() -> store.queue(mine, 1))).hasSize(1);
    }

    private static ProposalReviewStore.QueueEntry entryFor(List<ProposalReviewStore.QueueEntry> queue,
            SourceDocument document) {
        return queue.stream().filter(e -> e.documentId().equals(document.id())).findFirst().orElse(null);
    }

    @Test
    void theSchemaKeepsDecisionsConsistent() {
        SourceDocument document = withProposals();
        UUID id = pending(document).get(1).id();
        // Rejections need a reason, edits need fields, supersession needs a newer version.
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET status = 'rejected', reviewed_by = :r, "
                + "reviewed_at = now() WHERE id = :id").param("r", reviewer).param("id", id).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET status = 'edited', reviewed_by = :r, "
                + "reviewed_at = now(), approved_kind = 'equipment', approved_title = 'Frame', "
                + "approved_instructions = '', approved_audience = 'patient', approved_due_date = '2026-03-05' "
                + "WHERE id = :id").param("r", reviewer).param("id", id).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET status = 'superseded', reviewed_by = :r, "
                + "reviewed_at = now(), superseded_by_version = 1 WHERE id = :id")
                .param("r", reviewer).param("id", id).update()).isInstanceOf(DataAccessException.class);
        // Only reviewers decide.
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET status = 'rejected', reviewed_by = :r, "
                + "reviewed_at = now(), decision_reason = 'no' WHERE id = :id")
                .param("r", coordinator).param("id", id).update()).isInstanceOf(DataAccessException.class);
        // What the model proposed is fixed even while pending.
        assertThatThrownBy(() -> jdbc.sql("UPDATE task_proposals SET title = 'Other' WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);

        assertThat(tx(() -> store.reject(caseId, id, "Delivered on the ward", reviewer)).proposal().review().reason())
                .isEqualTo("Delivered on the ward");
    }
}
