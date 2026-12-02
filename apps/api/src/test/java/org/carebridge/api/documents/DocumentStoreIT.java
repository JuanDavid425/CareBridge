package org.carebridge.api.documents;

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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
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

/** V5 schema rules and {@link JdbcDocumentStore} on PostgreSQL, on top of the demo seed. */
class DocumentStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcDocumentStore store;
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
        store = new JdbcDocumentStore(jdbc);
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

    private static NewVersion version(String fileName, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return new NewVersion(fileName, NoteTextExtractor.read(NoteTextExtractor.mediaTypeFor(fileName), bytes));
    }

    private static SourceDocument newDocument(String text) {
        return tx(() -> store.create(caseId, unitId, DocumentKind.NURSING_NOTE, "Nursing note",
                version("nursing.txt", text), coordinator));
    }

    @Test
    void createsListsAndVersionsDocuments() {
        SourceDocument created = newDocument("SYNTHETIC nursing note\nSleeps well.\n");

        assertThat(created.currentVersion()).isEqualTo(1);
        assertThat(created.current().fileName()).isEqualTo("nursing.txt");
        assertThat(created.current().lineCount()).isEqualTo(2);
        assertThat(created.current().uploadedByName()).isNotBlank();
        assertThat(store.listForCase(caseId)).extracting(SourceDocument::id).contains(created.id());

        SourceDocument v2 = tx(() -> store.addVersion(created.id(), 1,
                version("nursing.md", "SYNTHETIC nursing note\nSleeps well.\nEats well.\n"), coordinator));
        assertThat(v2.currentVersion()).isEqualTo(2);
        assertThat(v2.current().mediaType()).isEqualTo("text/markdown");
        assertThat(store.versions(created.id())).extracting(DocumentVersion::version).containsExactly(2, 1);
        assertThat(store.version(created.id(), 1)).hasValueSatisfying(v ->
                assertThat(v.textSha256()).isEqualTo(created.current().textSha256()));

        UUID otherCase = jdbc.sql("SELECT id FROM discharge_cases WHERE id <> :id LIMIT 1").param("id", caseId)
                .query(UUID.class).single();
        assertThat(store.find(otherCase, created.id())).isEmpty();
    }

    @Test
    void staleVersionsAreRefusedAndConcurrentUploadsHaveOneWinner() throws Exception {
        SourceDocument created = newDocument("SYNTHETIC race note\n");
        assertThatThrownBy(() -> tx(() -> store.addVersion(created.id(), 2,
                version("n.txt", "SYNTHETIC race note\nB\n"), coordinator)))
                .isInstanceOf(StaleDocumentVersionException.class);

        int writers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            NewVersion next = version("n" + i + ".txt", "SYNTHETIC race note\nwriter " + i + "\n");
            Callable<Boolean> write = () -> {
                start.await();
                try {
                    tx(() -> store.addVersion(created.id(), 1, next, coordinator));
                    return true;
                } catch (StaleDocumentVersionException e) {
                    return false;
                }
            };
            results.add(pool.submit(write));
        }
        start.countDown();
        int winners = 0;
        for (Future<Boolean> result : results) {
            winners += result.get() ? 1 : 0;
        }
        pool.shutdown();

        assertThat(winners).isEqualTo(1);
        assertThat(store.versions(created.id())).extracting(DocumentVersion::version).containsExactly(2, 1);
    }

    @Test
    void versionsAreAppendOnlyAndGapFree() {
        SourceDocument created = newDocument("SYNTHETIC append-only note\n");
        UUID id = created.id();

        assertThatThrownBy(() -> jdbc.sql("UPDATE source_document_versions SET file_name = 'x.txt' WHERE document_id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM source_document_versions WHERE document_id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM source_documents WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        // Version 2 cannot be inserted before the document points at it.
        assertThatThrownBy(() -> insertVersion(id, 2, "a.txt", created.current().contentSha256()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE source_documents SET current_version = 3 WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE source_documents SET title = 'Renamed' WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE source_documents SET case_id = gen_random_uuid() WHERE id = :id")
                .param("id", id).update()).isInstanceOf(DataAccessException.class);
        assertThat(store.versions(id)).hasSize(1);
    }

    @Test
    void constraintsRejectInconsistentMetadata() {
        String hash = ContentHashes.sha256("x");
        UUID otherUnit = jdbc.sql("SELECT id FROM care_units WHERE id <> :u LIMIT 1").param("u", unitId)
                .query(UUID.class).single();

        // The document must sit in its case's own care unit.
        assertThatThrownBy(() -> tx(() -> store.create(caseId, otherUnit, DocumentKind.OTHER, "Note",
                version("n.txt", "SYNTHETIC\n"), coordinator))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> tx(() -> store.create(caseId, unitId, DocumentKind.OTHER, " padded",
                version("n.txt", "SYNTHETIC\n"), coordinator))).isInstanceOf(DataAccessException.class);

        SourceDocument created = newDocument("SYNTHETIC constraint note\n");
        jdbc.sql("UPDATE source_documents SET current_version = 2 WHERE id = :id").param("id", created.id()).update();
        assertThatThrownBy(() -> insertVersion(created.id(), 2, "../etc.txt", hash))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertVersion(created.id(), 2, "note.pdf", hash))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO source_document_versions (document_id, version, file_name, media_type, byte_size,
                    content_sha256, text_sha256, char_count, line_count, storage_key)
                VALUES (:id, 2, 'n.txt', 'text/plain', 10, :h, :h, 1, 1, :other)
                """).param("id", created.id()).param("h", hash).param("other", ContentHashes.sha256("y")).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO source_document_versions (document_id, version, file_name, media_type, byte_size,
                    content_sha256, text_sha256, char_count, line_count, storage_key)
                VALUES (:id, 2, 'n.txt', 'text/plain', 262145, :h, :h, 1, 1, :h)
                """).param("id", created.id()).param("h", hash).update())
                .isInstanceOf(DataAccessException.class);
        insertVersion(created.id(), 2, "a".repeat(117) + ".md", hash);
    }

    @Test
    void careTeamsCanReadDocuments() {
        List<String> rows = jdbc.sql("SELECT role || ' ' || scope FROM role_permissions WHERE permission = 'document.read' ORDER BY role")
                .query(String.class).list();
        assertThat(rows).containsExactly("coordinator unit", "reviewer unit");
    }

    private static void insertVersion(UUID id, int version, String fileName, String hash) {
        jdbc.sql("""
                INSERT INTO source_document_versions (document_id, version, file_name, media_type, byte_size,
                    content_sha256, text_sha256, char_count, line_count, storage_key)
                VALUES (:id, :v, :name, 'text/plain', 10, :h, :h, 1, 1, :h)
                """).param("id", id).param("v", version).param("name", fileName).param("h", hash).update();
    }
}
