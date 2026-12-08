package org.carebridge.api.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.web.servlet.ResultActions;

/**
 * Reviewer decisions through the real filter chain with in-memory stores and the mock provider.
 * Case 008 (unit 01, discharge 2026-03-04) has Maya (coordinator) and Okafor (reviewer) on its team.
 * The note yields a follow-up proposal due in 14 days and a walking-frame proposal with no timing.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ProposalReviewApiTest {

    private static final String CASE_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId();
    private static final UUID CASE_ID = TestCases.CASE_008.caseId();

    private static final String NOTE = """
            # Discharge summary (DEMO)
            SYNTHETIC: Señor Quintanilla went home on day 3.
            - Book a follow-up appointment at the falls clinic within 14 days.
            - Arrange a walking frame before discharge.
            """;
    private static final String SHA = ContentHashes.sha256(NOTE);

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

    private MockHttpSession maya;
    private MockHttpSession okafor;
    private String documentId;
    private String followUp;
    private String frame;

    @BeforeEach
    void extract() throws Exception {
        cases.reset();
        documents.reset();
        plans.reset();
        extractions.reset();
        ((InMemoryDocumentStorage) storage).clear();
        maya = signIn("maya.coordinator");
        okafor = signIn("okafor.reviewer");
        documentId = body(mvc.perform(multipart(CASE_008 + "/documents")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                NOTE.getBytes(StandardCharsets.UTF_8)))
                        .param("kind", "discharge_summary").param("title", "Discharge summary")
                        .session(maya).with(csrf()))
                .andExpect(status().isCreated()).andReturn()).get("id").asText();
        mvc.perform(post(CASE_008 + "/extractions").session(maya).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentId\": \"%s\"}".formatted(documentId)))
                .andExpect(status().isAccepted());
        JsonNode items = body(mvc.perform(get(CASE_008 + "/proposals").session(okafor))
                .andExpect(jsonPath("$.items[*].kind", contains("follow_up_appointment", "equipment")))
                .andReturn()).get("items");
        followUp = items.get(0).get("id").asText();
        frame = items.get(1).get("id").asText();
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

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private ResultActions decide(MockHttpSession session, String proposalId, String body) throws Exception {
        return mvc.perform(post(CASE_008 + "/proposals/" + proposalId + "/decision").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String accept(String edits) {
        return "{\"decision\": \"accept\", \"sourceTextSha256\": \"%s\"%s}".formatted(SHA,
                edits == null ? "" : ", \"edits\": " + edits);
    }

    private static String reject(String reason) {
        return "{\"decision\": \"reject\", \"sourceTextSha256\": \"%s\", \"reason\": %s}".formatted(SHA,
                reason == null ? "null" : "\"" + reason + "\"");
    }

    private ResultActions plan() throws Exception {
        return mvc.perform(get(CASE_008 + "/plan").session(okafor)).andExpect(status().isOk());
    }

    @Test
    void acceptingAsProposedCreatesAPlanTaskAndRecordsTheReviewer(CapturedOutput output) throws Exception {
        JsonNode decided = body(decide(okafor, followUp, accept(null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("accepted"))
                .andExpect(jsonPath("$.proposal.review.reviewer").value("okafor.reviewer (DEMO)"))
                .andExpect(jsonPath("$.proposal.review.approved.dueDate").value("2026-03-18"))
                .andExpect(jsonPath("$.proposal.review.approved.kind").value("follow_up_appointment"))
                .andExpect(jsonPath("$.proposal.review.changes", hasSize(0)))
                .andExpect(jsonPath("$.planRevision").value(1))
                .andReturn());
        String taskId = decided.get("taskId").asText();
        assertThat(decided.at("/proposal/review/taskId").asText()).isEqualTo(taskId);

        plan().andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.tasks", hasSize(1)))
                .andExpect(jsonPath("$.tasks[0].id").value(taskId))
                .andExpect(jsonPath("$.tasks[0].origin").value("proposal"))
                .andExpect(jsonPath("$.tasks[0].status").value("todo"))
                .andExpect(jsonPath("$.tasks[0].assignee").value(nullValue()));
        mvc.perform(get(CASE_008 + "/plan/events").session(okafor))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].type").value("task_from_proposal"))
                .andExpect(jsonPath("$[0].changedFields", hasSize(0)))
                .andExpect(jsonPath("$[0].beforeSha256").value(nullValue()))
                .andExpect(jsonPath("$[0].actor").value("okafor.reviewer (DEMO)"));

        // The care team reads the decision back; the other proposal is still waiting.
        mvc.perform(get(CASE_008 + "/proposals/" + followUp).session(maya))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.review.taskId").value(taskId));
        mvc.perform(get(CASE_008 + "/proposals?status=pending").session(maya))
                .andExpect(jsonPath("$.items[*].id", contains(frame)));

        assertThat(output.getAll()).contains("Proposal decided: proposal=" + followUp + " status=accepted")
                .doesNotContain("Quintanilla", "falls clinic", "walking frame");
    }

    @Test
    void editsBecomeTheTaskAndTheDiffKeepsTheModelsValues() throws Exception {
        // The note gave no timing for the frame, so the reviewer has to choose one.
        decide(okafor, frame, accept(null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.dueDate").exists());
        decide(okafor, frame, accept("{\"dueDate\": \"2026-03-03\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.dueDate").value("A task cannot be due before discharge."));
        decide(okafor, frame, accept("{\"kind\": \"surgery\", \"title\": \"  \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.kind").exists())
                .andExpect(jsonPath("$.error.fields.title").exists());
        plan().andExpect(jsonPath("$.revision").value(0));

        decide(okafor, frame, accept("""
                {"title": "Deliver  a walking frame", "audience": "caregiver", "dueDate": "2026-03-05",
                 "kind": "equipment"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("edited"))
                // The proposal still says what the model proposed.
                .andExpect(jsonPath("$.proposal.audience").value("patient"))
                .andExpect(jsonPath("$.proposal.review.approved.title").value("Deliver a walking frame"))
                .andExpect(jsonPath("$.proposal.review.changes[*].field", contains("title", "audience", "dueDate")))
                .andExpect(jsonPath("$.proposal.review.changes[1].proposed").value("patient"))
                .andExpect(jsonPath("$.proposal.review.changes[1].approved").value("caregiver"))
                .andExpect(jsonPath("$.proposal.review.changes[2].proposed").value(nullValue()))
                .andExpect(jsonPath("$.proposal.review.changes[2].approved").value("2026-03-05"));

        plan().andExpect(jsonPath("$.tasks[0].title").value("Deliver a walking frame"))
                .andExpect(jsonPath("$.tasks[0].audience").value("caregiver"))
                .andExpect(jsonPath("$.tasks[0].dueDate").value("2026-03-05"));
        mvc.perform(get(CASE_008 + "/plan/events").session(okafor))
                .andExpect(jsonPath("$[0].changedFields", contains("title", "audience", "dueDate")));
    }

    @Test
    void editsEqualToTheProposalCountAsAPlainAccept() throws Exception {
        decide(okafor, followUp, accept("{\"kind\": \"follow_up_appointment\", \"dueDate\": \"2026-03-18\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("accepted"));
    }

    @Test
    void rejectingNeedsAReasonAndLeavesThePlanAlone() throws Exception {
        decide(okafor, frame, reject(null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.reason").exists());
        decide(okafor, frame, reject("x".repeat(501)))
                .andExpect(status().isUnprocessableEntity());
        decide(okafor, frame, reject("Frame was delivered on the ward"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proposal.status").value("rejected"))
                .andExpect(jsonPath("$.proposal.review.reason").value("Frame was delivered on the ward"))
                .andExpect(jsonPath("$.proposal.review.approved").value(nullValue()))
                .andExpect(jsonPath("$.taskId").value(nullValue()));
        plan().andExpect(jsonPath("$.revision").value(0)).andExpect(jsonPath("$.tasks", hasSize(0)));

        // Decided once: neither a second reject nor an accept goes through.
        decide(okafor, frame, reject("again"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value(ProposalReviewService.PROPOSAL_DECIDED));
        decide(okafor, frame, accept("{\"dueDate\": \"2026-03-05\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value(ProposalReviewService.PROPOSAL_DECIDED));
        plan().andExpect(jsonPath("$.revision").value(0));
    }

    @Test
    void decisionsMustNameTheTextTheReviewerRead() throws Exception {
        decide(okafor, followUp, "{\"decision\": \"accept\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.sourceTextSha256").exists());
        decide(okafor, followUp, "{\"decision\": \"approve\", \"sourceTextSha256\": \"%s\"}".formatted(SHA))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.decision").exists());
        decide(okafor, followUp, "{\"decision\": \"accept\", \"sourceTextSha256\": \"%s\"}"
                        .formatted(ContentHashes.sha256(NOTE + "edited")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value(ProposalReviewService.SOURCE_MISMATCH));
        mvc.perform(get(CASE_008 + "/proposals/" + followUp).session(okafor))
                .andExpect(jsonPath("$.status").value("pending"));
        plan().andExpect(jsonPath("$.revision").value(0));
    }

    @Test
    void aNewNoteVersionSupersedesPendingProposals() throws Exception {
        mvc.perform(multipart(CASE_008 + "/documents/" + documentId + "/versions")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                (NOTE + "- Teach the caregiver the exercise sheet.\n").getBytes(StandardCharsets.UTF_8)))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isCreated());

        // The span points into version 1, so the decision is refused and the proposal closed.
        decide(okafor, followUp, accept(null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value(ProposalReviewService.PROPOSAL_STALE));
        mvc.perform(get(CASE_008 + "/proposals/" + followUp).session(okafor))
                .andExpect(jsonPath("$.status").value("superseded"))
                .andExpect(jsonPath("$.review.supersededByVersion").value(2))
                .andExpect(jsonPath("$.review.taskId").value(nullValue()));
        decide(okafor, followUp, reject("late"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value(ProposalReviewService.PROPOSAL_STALE));

        // The rest go in one call; a second call finds nothing left.
        mvc.perform(post(CASE_008 + "/proposals/supersede-stale").session(okafor).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.superseded").value(1));
        mvc.perform(post(CASE_008 + "/proposals/supersede-stale").session(okafor).with(csrf()))
                .andExpect(jsonPath("$.superseded").value(0));
        mvc.perform(get(CASE_008 + "/proposals?status=superseded").session(maya))
                .andExpect(jsonPath("$.items", hasSize(2)));
        plan().andExpect(jsonPath("$.revision").value(0));
    }

    @Test
    void onlyReviewersOfTheCareTeamDecide() throws Exception {
        for (String handle : new String[] {"maya.coordinator", "chen.coordinator", "lee.admin", "alvarez.patient"}) {
            MockHttpSession session = signIn(handle);
            decide(session, followUp, accept(null)).andExpect(status().isForbidden());
            mvc.perform(post(CASE_008 + "/proposals/supersede-stale").session(session).with(csrf()))
                    .andExpect(status().isForbidden());
        }
        decide(okafor, UUID.randomUUID().toString(), accept(null)).andExpect(status().isNotFound());
        // Through another case, the case's care team is checked first: Okafor is not on case 011's.
        mvc.perform(post("/api/v1/cases/" + TestCases.CASE_011.caseId() + "/proposals/" + followUp + "/decision")
                        .session(okafor).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(accept(null)))
                .andExpect(status().isForbidden());
        mvc.perform(get(CASE_008 + "/proposals/" + followUp).session(okafor))
                .andExpect(jsonPath("$.status").value("pending"));
        plan().andExpect(jsonPath("$.revision").value(0));
    }

    @Test
    void aPlanInReviewTakesNoNewTasksAndAClosedCaseTakesNoDecisions() throws Exception {
        cases.changeStatus(CASE_ID, 1, CaseStatus.OPEN, CaseStatus.PLANNING, null);
        cases.changeStatus(CASE_ID, 2, CaseStatus.PLANNING, CaseStatus.REVIEW, null);
        decide(okafor, followUp, accept(null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_in_review"));
        decide(okafor, followUp, reject("Already booked by the ward")).andExpect(status().isOk());

        cases.changeStatus(CASE_ID, 3, CaseStatus.REVIEW, CaseStatus.ACTIVE, null);
        cases.changeStatus(CASE_ID, 4, CaseStatus.ACTIVE, CaseStatus.CLOSED, null);
        decide(okafor, frame, reject("Closed"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("case_closed"));
        mvc.perform(post(CASE_008 + "/proposals/supersede-stale").session(okafor).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void theQueueCountsPendingProposalsPerNoteVersionForTheReviewerOnly() throws Exception {
        mvc.perform(get("/api/v1/review-queue").session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].case.id").value(CASE_ID.toString()))
                .andExpect(jsonPath("$.items[0].case.reference").value("DEMO-CASE-008"))
                .andExpect(jsonPath("$.items[0].document.id").value(documentId))
                .andExpect(jsonPath("$.items[0].document.version").value(1))
                .andExpect(jsonPath("$.items[0].pending").value(2))
                .andExpect(jsonPath("$.items[0].stale").value(false))
                .andExpect(jsonPath("$.pendingTotal").value(2))
                .andExpect(jsonPath("$.truncated").value(false))
                // Counts and labels only: no proposal text leaves through the queue.
                .andExpect(jsonPath("$.items[0].title").doesNotExist());

        decide(okafor, frame, reject("Delivered on the ward")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/review-queue").session(okafor))
                .andExpect(jsonPath("$.items[0].pending").value(1))
                .andExpect(jsonPath("$.pendingTotal").value(1));

        // A newer note version marks the rest stale until they are superseded.
        mvc.perform(multipart(CASE_008 + "/documents/" + documentId + "/versions")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                (NOTE + "- Teach the caregiver the exercise sheet.\n").getBytes(StandardCharsets.UTF_8)))
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").session(maya).with(csrf()))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/review-queue").session(okafor))
                .andExpect(jsonPath("$.items[0].stale").value(true))
                .andExpect(jsonPath("$.items[0].document.currentVersion").value(2));
        mvc.perform(post(CASE_008 + "/proposals/supersede-stale").session(okafor).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/review-queue").session(okafor))
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.pendingTotal").value(0));
    }

    @Test
    void theQueueIsForReviewersAndOnlyTheirCareTeams() throws Exception {
        mvc.perform(get("/api/v1/review-queue").session(maya))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"));
        mvc.perform(get("/api/v1/review-queue").session(signIn("lee.admin")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/review-queue").session(signIn("alvarez.patient")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/review-queue")).andExpect(status().isUnauthorized());

        // A closed case's proposals can no longer be decided, so they leave the queue.
        cases.changeStatus(CASE_ID, 1, CaseStatus.OPEN, CaseStatus.CLOSED, InMemoryIdentityStore.idOf("maya.coordinator"));
        mvc.perform(get("/api/v1/review-queue").session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }
}
