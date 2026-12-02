package org.carebridge.api.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.carebridge.api.cases.CaseStatus;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryDocumentStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.TestCases;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

/**
 * Source document endpoints through the real filter chain with in-memory stores. Case 008 (unit 01)
 * has Maya (coordinator) and Okafor (reviewer) on its care team; Chen works in unit 02; nobody is
 * assigned to Case 011.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class DocumentApiTest {

    private static final String DOCS_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId() + "/documents";
    private static final String DOCS_011 = "/api/v1/cases/" + TestCases.CASE_011.caseId() + "/documents";
    private static final String DOCS_021 = "/api/v1/cases/" + TestCases.CASE_021.caseId() + "/documents";

    /** Distinctive text, so log assertions can look for it. */
    private static final String NOTE_V1 = "# Discharge summary (DEMO)\nSYNTHETIC: Tomás walks with a frame.\n";
    private static final String NOTE_V2 = "# Discharge summary (DEMO)\nSYNTHETIC: Tomás walks unaided.\nCall the clinic.\n";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryDocumentStore documents;

    @Autowired
    private DocumentStorage storage;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void reset() {
        cases.reset();
        documents.reset();
        memoryStorage().clear();
    }

    private InMemoryDocumentStorage memoryStorage() {
        return (InMemoryDocumentStorage) storage;
    }

    private MockHttpSession signIn(String handle) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"handle\": \"%s\", \"password\": \"%s\"}"
                                .formatted(handle, InMemoryIdentityStore.PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private static MockMultipartFile file(String name, String type, String text) {
        return file(name, type, text.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile file(String name, String type, byte[] bytes) {
        return new MockMultipartFile("file", name, type, bytes);
    }

    private static MockMultipartHttpServletRequestBuilder upload(String url, MockMultipartFile file) {
        return upload(url, file, "discharge_summary", "Discharge summary");
    }

    private static MockMultipartHttpServletRequestBuilder upload(String url, MockMultipartFile file, String kind,
            String title) {
        MockMultipartHttpServletRequestBuilder request = multipart(url);
        if (file != null) {
            request.file(file);
        }
        request.param("kind", kind).param("title", title);
        return request;
    }

    private JsonNode uploadV1(MockHttpSession session) throws Exception {
        String body = mvc.perform(upload(DOCS_008, file("summary.md", "text/markdown", NOTE_V1))
                        .session(session).with(csrf()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    // ---- upload, list, detail, preview -------------------------------------------------------

    @Test
    void coordinatorUploadsANoteAndTheCareTeamCanReadIt() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        mvc.perform(upload(DOCS_008, file("C:\\notes\\summary.md", "text/markdown", NOTE_V1),
                        "discharge_summary", "  Discharge   summary ").session(maya).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v1\""))
                .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.startsWith(DOCS_008 + "/")))
                .andExpect(jsonPath("$.kind").value("discharge_summary"))
                .andExpect(jsonPath("$.title").value("Discharge summary"))
                .andExpect(jsonPath("$.currentVersion").value(1))
                .andExpect(jsonPath("$.current.fileName").value("summary.md"))
                .andExpect(jsonPath("$.current.mediaType").value("text/markdown"))
                .andExpect(jsonPath("$.current.byteSize").value(NOTE_V1.getBytes(StandardCharsets.UTF_8).length))
                .andExpect(jsonPath("$.current.contentSha256").value(ContentHashes.sha256(NOTE_V1)))
                .andExpect(jsonPath("$.current.lineCount").value(2))
                .andExpect(jsonPath("$.current.uploadedBy").value(org.hamcrest.Matchers.notNullValue()))
                .andExpect(jsonPath("$.text").doesNotExist());
        assertThat(memoryStorage().get(ContentHashes.sha256(NOTE_V1))).isPresent();

        MockHttpSession okafor = signIn("okafor.reviewer");
        String id = mvc.perform(get(DOCS_008).session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].current.version").value(1))
                .andReturn().getResponse().getContentAsString();
        String documentId = json.readTree(id).at("/items/0/id").asText();

        mvc.perform(get(DOCS_008 + "/" + documentId).session(okafor))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v1\""))
                .andExpect(jsonPath("$.versions[*].version", contains(1)));

        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/1/preview").session(okafor))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.text").value(NOTE_V1))
                .andExpect(jsonPath("$.offsetUnit").value("code_point"))
                .andExpect(jsonPath("$.textSha256").value(ContentHashes.sha256(NOTE_V1)))
                .andExpect(jsonPath("$.charCount").value(NOTE_V1.codePointCount(0, NOTE_V1.length())))
                .andExpect(jsonPath("$.lines[0].start").value(0))
                .andExpect(jsonPath("$.lines[0].end").value(26))
                .andExpect(jsonPath("$.lines[1].start").value(27))
                .andExpect(jsonPath("$.lines[1].end").value(63));
    }

    @Test
    void newVersionsNeedTheCurrentVersionAndDifferentText() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = uploadV1(maya).get("id").asText();
        String versions = DOCS_008 + "/" + documentId + "/versions";

        mvc.perform(multipart(versions).file(file("summary.md", "text/markdown", NOTE_V2)).session(maya).with(csrf()))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(multipart(versions).file(file("summary.md", "text/markdown", NOTE_V1.replace("\n", "\r\n")))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("unchanged_content"));
        assertThat(memoryStorage().size()).isEqualTo(1);
        mvc.perform(multipart(versions).file(file("summary-v2.md", "text/markdown", NOTE_V2))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""))
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/versions/2")))
                .andExpect(jsonPath("$.currentVersion").value(2))
                .andExpect(jsonPath("$.current.fileName").value("summary-v2.md"));
        // A second tab still holding v1.
        mvc.perform(multipart(versions).file(file("other.md", "text/markdown", NOTE_V2 + "More.\n"))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isPreconditionFailed())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""))
                .andExpect(jsonPath("$.error.code").value("stale_version"));

        mvc.perform(get(DOCS_008 + "/" + documentId).session(maya))
                .andExpect(jsonPath("$.versions[*].version", contains(2, 1)));
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/1/preview").session(maya))
                .andExpect(jsonPath("$.text").value(NOTE_V1));
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/2/preview").session(maya))
                .andExpect(jsonPath("$.text").value(NOTE_V2))
                .andExpect(jsonPath("$.lines", hasSize(3)));
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/3/preview").session(maya))
                .andExpect(status().isNotFound());
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/0/preview").session(maya))
                .andExpect(status().isNotFound());
    }

    // ---- access ------------------------------------------------------------------------------

    @Test
    void reviewersReadButCannotUpload() throws Exception {
        String documentId = uploadV1(signIn("maya.coordinator")).get("id").asText();
        MockHttpSession okafor = signIn("okafor.reviewer");

        mvc.perform(upload(DOCS_008, file("x.txt", "text/plain", NOTE_V2)).session(okafor).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"));
        mvc.perform(multipart(DOCS_008 + "/" + documentId + "/versions").file(file("x.txt", "text/plain", NOTE_V2))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(okafor).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void staffOutsideTheCareTeamGetTheSharedForbiddenWhateverTheySend() throws Exception {
        String documentId = uploadV1(signIn("maya.coordinator")).get("id").asText();
        MockHttpSession chen = signIn("chen.coordinator");

        mvc.perform(get(DOCS_008).session(chen)).andExpect(status().isForbidden());
        mvc.perform(get(DOCS_008 + "/" + documentId).session(chen)).andExpect(status().isForbidden());
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/1/preview").session(chen))
                .andExpect(status().isForbidden());
        // A bad file does not reveal anything either: access is decided first.
        mvc.perform(upload(DOCS_008, file("x.pdf", "application/pdf", new byte[] {1, 2})).session(chen).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(upload(DOCS_008, null).session(chen).with(csrf())).andExpect(status().isForbidden());

        // Same unit, but not on the care team.
        MockHttpSession maya = signIn("maya.coordinator");
        mvc.perform(get(DOCS_011).session(maya)).andExpect(status().isForbidden());
        mvc.perform(upload(DOCS_011, file("n.txt", "text/plain", NOTE_V1)).session(maya).with(csrf()))
                .andExpect(status().isForbidden());
        // A document id under a case it does not belong to.
        mvc.perform(get(DOCS_021 + "/" + documentId).session(chen)).andExpect(status().isNotFound());
        mvc.perform(get(DOCS_021 + "/" + documentId + "/versions/1/preview").session(chen))
                .andExpect(status().isNotFound());
        assertThat(memoryStorage().size()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"lee.admin", "alvarez.patient", "alvarez.caregiver"})
    void nonStaffRolesAreRefused(String handle) throws Exception {
        String documentId = uploadV1(signIn("maya.coordinator")).get("id").asText();
        MockHttpSession session = signIn(handle);

        mvc.perform(get(DOCS_008).session(session)).andExpect(status().isForbidden());
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/1/preview").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", NOTE_V1)).session(session).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void anonymousCallersAndMissingCsrfTokensAreRefused() throws Exception {
        mvc.perform(get(DOCS_008)).andExpect(status().isUnauthorized());
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", NOTE_V1)).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", NOTE_V1)).session(signIn("maya.coordinator")))
                .andExpect(status().isForbidden());
        assertThat(memoryStorage().size()).isZero();
    }

    @Test
    void unknownCasesAndDocumentsAre404() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        mvc.perform(get("/api/v1/cases/" + UUID.randomUUID() + "/documents").session(maya))
                .andExpect(status().isNotFound());
        mvc.perform(get(DOCS_008 + "/" + UUID.randomUUID()).session(maya)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"));
        mvc.perform(get(DOCS_008 + "/not-a-uuid").session(maya)).andExpect(status().isBadRequest());
    }

    // ---- rejected uploads --------------------------------------------------------------------

    @Test
    void rejectedUploadsStoreNothing() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");

        mvc.perform(upload(DOCS_008, null).session(maya).with(csrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.file").exists());
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", NOTE_V1), "x-ray", " ").session(maya).with(csrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.kind").exists())
                .andExpect(jsonPath("$.error.fields.title").exists());
        mvc.perform(upload(DOCS_008, file("scan.pdf", "application/pdf", NOTE_V1)).session(maya).with(csrf()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("unsupported_type"));
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", "SYNTHETIC José".getBytes(StandardCharsets.ISO_8859_1)))
                        .session(maya).with(csrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("not_utf8"));
        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", "Discharge note\nWalk daily.\n"))
                        .session(maya).with(csrf()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("missing_synthetic_marker"));
        byte[] big = ("SYNTHETIC\n" + ("x".repeat(99) + "\n").repeat(2700)).getBytes(StandardCharsets.UTF_8);
        mvc.perform(upload(DOCS_008, file("big.txt", "text/plain", big)).session(maya).with(csrf()))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error.code").value("file_too_large"));

        assertThat(memoryStorage().size()).isZero();
        mvc.perform(get(DOCS_008).session(maya)).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void closedCasesTakeNoNewDocumentsButStayReadable() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = uploadV1(maya).get("id").asText();
        cases.changeStatus(TestCases.CASE_008.caseId(), 1, CaseStatus.OPEN, CaseStatus.CLOSED, null);

        mvc.perform(upload(DOCS_008, file("n.txt", "text/plain", NOTE_V2)).session(maya).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("case_closed"));
        mvc.perform(multipart(DOCS_008 + "/" + documentId + "/versions").file(file("n.txt", "text/plain", NOTE_V2))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/1/preview").session(maya))
                .andExpect(status().isOk());
    }

    // ---- integrity and logs ------------------------------------------------------------------

    @Test
    void previewRefusesStoredContentThatNoLongerMatchesItsHash() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = uploadV1(maya).get("id").asText();
        String key = ContentHashes.sha256(NOTE_V1);
        String preview = DOCS_008 + "/" + documentId + "/versions/1/preview";

        memoryStorage().corrupt(key, NOTE_V1.replace("frame", "cane").getBytes(StandardCharsets.UTF_8));
        mvc.perform(get(preview).session(maya))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("integrity_check_failed"))
                .andExpect(jsonPath("$.text").doesNotExist());

        memoryStorage().remove(key);
        mvc.perform(get(preview).session(maya))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("integrity_check_failed"));
    }

    @Test
    void logsNeverContainNoteTextOrFileNames(CapturedOutput output) throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = uploadV1(maya).get("id").asText();
        mvc.perform(multipart(DOCS_008 + "/" + documentId + "/versions")
                        .file(file("secret-name.md", "text/markdown", NOTE_V2))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isCreated());
        mvc.perform(upload(DOCS_008, file("other-secret.txt", "text/plain", "Walks with a frame daily.\n"))
                        .session(maya).with(csrf()))
                .andExpect(status().isUnprocessableEntity());
        memoryStorage().corrupt(ContentHashes.sha256(NOTE_V2), "SYNTHETIC tampered".getBytes(StandardCharsets.UTF_8));
        mvc.perform(get(DOCS_008 + "/" + documentId + "/versions/2/preview").session(maya))
                .andExpect(status().isInternalServerError());

        // Application log lines only; MockMvc's own request dumps are test output.
        String logs = output.getAll().lines().filter(line -> line.contains("[carebridge-api]"))
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logs)
                .contains("Document uploaded", "Document version added", "Document upload rejected",
                        "Document integrity check failed")
                .contains(documentId)
                .doesNotContain("walks", "with a frame", "tampered", "secret-name", "other-secret", "summary.md");
    }
}
