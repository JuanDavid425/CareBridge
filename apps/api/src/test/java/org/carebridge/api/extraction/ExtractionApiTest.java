package org.carebridge.api.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.everyItem;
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
import org.carebridge.api.documents.ContentHashes;
import org.carebridge.api.documents.DocumentStorage;
import org.carebridge.api.documents.InMemoryDocumentStorage;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryDocumentStore;
import org.carebridge.api.testsupport.InMemoryExtractionStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.TestCases;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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

/**
 * Extraction endpoints through the real filter chain with in-memory stores and the mock provider;
 * jobs run inline. Case 008 (unit 01) has Maya (coordinator) and Okafor (reviewer) on its care team.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ExtractionApiTest {

    private static final String CASE_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId();
    private static final String CASE_011 = "/api/v1/cases/" + TestCases.CASE_011.caseId();

    /** Distinctive text, so log assertions can look for it. */
    private static final String NOTE = """
            # Discharge summary (DEMO)
            SYNTHETIC: Señor Quintanilla went home on day 3.
            - Book a follow-up appointment at the falls clinic within 14 days.
            - Arrange a walking frame before discharge.
            Weather was mild.
            """;
    private static final String NOTE_V2 = NOTE + "- Teach the caregiver the exercise sheet.\n";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryDocumentStore documents;

    @Autowired
    private InMemoryCarePlanStore plans;

    @Autowired
    private InMemoryExtractionStore extractions;

    @Autowired
    private DocumentStorage storage;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void reset() {
        cases.reset();
        documents.reset();
        plans.reset();
        extractions.reset();
        ((InMemoryDocumentStorage) storage).clear();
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

    private String upload(MockHttpSession session, String text) throws Exception {
        String body = mvc.perform(multipart(CASE_008 + "/documents")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                text.getBytes(StandardCharsets.UTF_8)))
                        .param("kind", "discharge_summary").param("title", "Discharge summary")
                        .session(session).with(csrf()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    private static String start(String documentId, Integer version) {
        return version == null ? "{\"documentId\": \"%s\"}".formatted(documentId)
                : "{\"documentId\": \"%s\", \"version\": %d}".formatted(documentId, version);
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void coordinatorStartsARunAndTheCareTeamSeesPendingProposalsWithSourceSpans(CapturedOutput output)
            throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya, NOTE);

        JsonNode job = body(mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, null)))
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.containsString(
                        CASE_008 + "/extractions/")))
                .andExpect(jsonPath("$.status").value("succeeded"))
                .andExpect(jsonPath("$.sourceVersion").value(1))
                .andExpect(jsonPath("$.sourceTextSha256").value(ContentHashes.sha256(NOTE)))
                .andExpect(jsonPath("$.promptVersion").value(ExtractionPrompt.VERSION))
                .andExpect(jsonPath("$.promptSha256").value(ExtractionPrompt.current().sha256()))
                .andExpect(jsonPath("$.provider").value("mock"))
                .andExpect(jsonPath("$.model").value(MockExtractionProvider.MODEL))
                .andExpect(jsonPath("$.proposalCount").value(2))
                .andExpect(jsonPath("$.rejectedCount").value(0))
                .andExpect(jsonPath("$.failureCode").doesNotExist())
                .andReturn());

        MockHttpSession okafor = signIn("okafor.reviewer");
        JsonNode proposals = body(mvc.perform(get(CASE_008 + "/proposals?status=pending").session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[*].status", everyItem(org.hamcrest.Matchers.is("pending"))))
                .andExpect(jsonPath("$.items[*].kind", contains("follow_up_appointment", "equipment")))
                .andExpect(jsonPath("$.items[*].confidence", contains("high", "medium")))
                .andExpect(jsonPath("$.items[0].dueInDays").value(14))
                .andExpect(jsonPath("$.items[0].jobId").value(job.get("id").asText()))
                .andExpect(jsonPath("$.items[0].source.documentId").value(documentId))
                .andExpect(jsonPath("$.items[0].source.version").value(1))
                .andReturn()).get("items");

        // Every span quotes the note the reviewer can open, by code points.
        String preview = body(mvc.perform(get(CASE_008 + "/documents/" + documentId + "/versions/1/preview")
                .session(okafor)).andReturn()).get("text").asText();
        for (JsonNode p : proposals) {
            JsonNode source = p.get("source");
            assertThat(source.get("textSha256").asText()).isEqualTo(ContentHashes.sha256(preview));
            String quote = CodePoints.slice(preview, source.get("start").asInt(), source.get("end").asInt());
            assertThat(quote).startsWith(p.get("kind").asText().equals("equipment") ? "Arrange" : "Book");
        }

        // The run lists for the team; Maya may start runs, Okafor may not.
        mvc.perform(get(CASE_008 + "/extractions").session(maya))
                .andExpect(jsonPath("$.canRequest").value(true))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].requestedBy").isNotEmpty());
        mvc.perform(get(CASE_008 + "/extractions").session(okafor))
                .andExpect(jsonPath("$.canRequest").value(false));
        mvc.perform(get(CASE_008 + "/extractions/" + job.get("id").asText()).session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("succeeded"));

        // Proposals never touch the plan.
        mvc.perform(get(CASE_008 + "/plan").session(okafor))
                .andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.tasks", hasSize(0)));

        assertThat(output.getAll()).contains("Extraction finished: job=" + job.get("id").asText())
                .doesNotContain("Quintanilla", "falls clinic", "walking frame");
    }

    @Test
    void startingTheSameVersionAgainReturnsTheExistingRunAndANewVersionGetsItsOwn() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya, NOTE);
        String first = body(mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(start(documentId, 1)))
                .andExpect(status().isAccepted()).andReturn()).get("id").asText();

        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, null)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/extractions/" + first)))
                .andExpect(jsonPath("$.id").value(first));

        mvc.perform(multipart(CASE_008 + "/documents/" + documentId + "/versions")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                NOTE_V2.getBytes(StandardCharsets.UTF_8)))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isCreated());
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, null)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.sourceVersion").value(2))
                .andExpect(jsonPath("$.proposalCount").value(3));

        mvc.perform(get(CASE_008 + "/proposals?documentId=" + documentId).session(maya))
                .andExpect(jsonPath("$.items", hasSize(5)))
                .andExpect(jsonPath("$.items[*].source.version", contains(1, 1, 2, 2, 2)));
        mvc.perform(get(CASE_008 + "/proposals?documentId=" + UUID.randomUUID()).session(maya))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(CASE_008 + "/extractions").session(maya))
                .andExpect(jsonPath("$.items[*].sourceVersion", contains(2, 1)));
    }

    @Test
    void onlyTheCaseCoordinatorMayStartARun() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya, NOTE);
        String request = start(documentId, null);

        mvc.perform(post(CASE_008 + "/extractions").session(signIn("okafor.reviewer")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"));
        mvc.perform(post(CASE_008 + "/extractions").session(signIn("chen.coordinator")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isForbidden());
        mvc.perform(post(CASE_008 + "/extractions").session(signIn("alvarez.patient")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isForbidden());
        mvc.perform(post(CASE_008 + "/extractions").session(maya)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isForbidden());
        // Maya's unit, but not on that case's care team; the document id of another case does not help.
        mvc.perform(post(CASE_011 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isForbidden());

        MockHttpSession chen = signIn("chen.coordinator");
        mvc.perform(get(CASE_008 + "/proposals").session(chen)).andExpect(status().isForbidden());
        mvc.perform(get(CASE_008 + "/extractions").session(chen)).andExpect(status().isForbidden());
        assertThat(extractions.jobs(TestCases.CASE_008.caseId())).isEmpty();
    }

    @Test
    void refusesUnknownDocumentsVersionsAndClosedCases() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya, NOTE);

        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(UUID.randomUUID().toString(), null)))
                .andExpect(status().isNotFound());
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, 2)))
                .andExpect(status().isNotFound());
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, 0)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.version").exists());
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.documentId").exists());
        mvc.perform(get(CASE_008 + "/extractions/" + UUID.randomUUID()).session(maya))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"));
        mvc.perform(get(CASE_008 + "/proposals?status=approved").session(maya))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fields.status").exists());

        cases.changeStatus(TestCases.CASE_008.caseId(), 1, CaseStatus.OPEN, CaseStatus.CLOSED, null);
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(start(documentId, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("case_closed"));
        mvc.perform(get(CASE_008 + "/extractions").session(maya))
                .andExpect(jsonPath("$.canRequest").value(false));
        assertThat(extractions.jobs(TestCases.CASE_008.caseId())).isEmpty();
    }
}
