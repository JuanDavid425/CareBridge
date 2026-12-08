package org.carebridge.api.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * What happens when the model misbehaves: it cannot be reached, answers with something that is
 * not a task list, crashes, or proposes tasks with wrong offsets and kinds outside the allowed
 * list. Every case must end with a recorded job, never with tasks in the plan or a publication,
 * and never with note text in the log. The provider is a mock; the executor runs jobs inline
 * unless a test makes it refuse them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ExtractionFailureApiTest {

    private static final String CASE_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId();

    /**
     * Code points: line 1 is 27 long ("…Øyvind 🙂" — the emoji is one code point, two UTF-16 units),
     * so the follow-up line starts at 28. Distinctive words let log assertions look for leaks.
     */
    private static final String NOTE = "SYNTHETIC: Øyvind Bergkvist 🙂\n"
            + "Book a follow-up appointment within 7 days.\n"
            + "Arrange a walking frame before discharge.\n";
    private static final int FOLLOW_UP = NOTE.codePointCount(0, NOTE.indexOf("Book"));
    private static final String FOLLOW_UP_QUOTE = "Book a follow-up appointment within 7 days.";
    private static final int FRAME = NOTE.codePointCount(0, NOTE.indexOf("Arrange"));
    private static final String FRAME_QUOTE = "Arrange a walking frame before discharge.";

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

    @MockitoBean
    private ExtractionProvider provider;

    @MockitoBean(name = ExtractionService.EXECUTOR)
    private Executor executor;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void clearStores() {
        cases.reset();
        documents.reset();
        plans.reset();
        extractions.reset();
        ((InMemoryDocumentStorage) storage).clear();
        reset(provider, executor);
        when(provider.name()).thenReturn("stub-model");
        when(provider.model()).thenReturn("stub-model-2026-12");
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any());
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

    private String upload(MockHttpSession session) throws Exception {
        String body = mvc.perform(multipart(CASE_008 + "/documents")
                        .file(new MockMultipartFile("file", "summary.md", "text/markdown",
                                NOTE.getBytes(StandardCharsets.UTF_8)))
                        .param("kind", "discharge_summary").param("title", "Discharge summary")
                        .session(session).with(csrf()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    private org.springframework.test.web.servlet.ResultActions start(MockHttpSession session, String documentId)
            throws Exception {
        return mvc.perform(post(CASE_008 + "/extractions").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"documentId\": \"%s\"}".formatted(documentId)));
    }

    private static ExtractionOutput.ProposedTask task(String kind, int start, int end, String quote) {
        return new ExtractionOutput.ProposedTask(kind, "Proposed task", "", "patient", null,
                new ExtractionOutput.SourceSpan(start, end, quote), "medium");
    }

    /** Nothing reached the plan: no tasks, no revision, no publication. */
    private void planUntouched() throws Exception {
        MockHttpSession okafor = signIn("okafor.reviewer");
        mvc.perform(get(CASE_008 + "/plan").session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.tasks", hasSize(0)))
                .andExpect(jsonPath("$.publishStatus").value("never_published"));
        mvc.perform(get(CASE_008 + "/plan/publications").session(okafor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void modelOutageFailsTheJobAndARetryAfterRecoveryGetsANewJob(CapturedOutput output) throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya);
        when(provider.extract(any())).thenThrow(new ExtractionProviderException(
                ExtractionProviderException.MODEL_UNAVAILABLE, "connect timed out"));

        String failed = json.readTree(start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("failed"))
                .andExpect(jsonPath("$.failureCode").value("model_unavailable"))
                .andExpect(jsonPath("$.provider").value("stub-model"))
                .andExpect(jsonPath("$.model").value("stub-model-2026-12"))
                .andExpect(jsonPath("$.proposalCount").value(0))
                .andExpect(jsonPath("$.rejectedCount").value(0))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString()).get("id").asText();
        mvc.perform(get(CASE_008 + "/proposals").session(maya)).andExpect(jsonPath("$.items", hasSize(0)));
        planUntouched();

        // A failed run does not block the version: once the model answers again a new run starts.
        reset(provider);
        when(provider.name()).thenReturn("stub-model");
        when(provider.model()).thenReturn("stub-model-2026-12");
        when(provider.extract(any())).thenReturn(new ExtractionOutput(List.of(
                task("follow_up_appointment", FOLLOW_UP, FOLLOW_UP + FOLLOW_UP_QUOTE.length(), FOLLOW_UP_QUOTE))));
        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("succeeded"))
                .andExpect(jsonPath("$.proposalCount").value(1));
        mvc.perform(get(CASE_008 + "/extractions").session(maya))
                .andExpect(jsonPath("$.items[*].status", contains("succeeded", "failed")))
                .andExpect(jsonPath("$.items[1].id").value(failed));
        // Still only a proposal waiting for a reviewer.
        mvc.perform(get(CASE_008 + "/proposals").session(maya))
                .andExpect(jsonPath("$.items[*].status", contains("pending")));
        planUntouched();

        assertThat(output.getAll()).contains("Extraction failed: job=" + failed + " code=model_unavailable")
                .doesNotContain("Bergkvist", "walking frame", "connect timed out");
    }

    @Test
    void anAnswerWithoutATaskListIsInvalidOutput() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya);
        when(provider.extract(any())).thenReturn(new ExtractionOutput(null));

        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("failed"))
                .andExpect(jsonPath("$.failureCode").value("invalid_output"));
        mvc.perform(get(CASE_008 + "/proposals").session(maya)).andExpect(jsonPath("$.items", hasSize(0)));
        planUntouched();
    }

    @Test
    void anUnexpectedCrashIsRecordedWithoutItsMessage(CapturedOutput output) throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya);
        // Parser errors can quote what they read; the message must never reach the log or the job.
        when(provider.extract(any())).thenThrow(new IllegalArgumentException(
                "Unexpected token near 'Øyvind Bergkvist walking frame'"));

        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("failed"))
                .andExpect(jsonPath("$.failureCode").value("internal_error"));
        planUntouched();
        assertThat(output.getAll()).contains("code=internal_error exception=java.lang.IllegalArgumentException")
                .doesNotContain("Bergkvist", "walking frame", "Unexpected token");
    }

    @Test
    void wrongOffsetsAndUnsupportedKindsAreRefusedItemByItem(CapturedOutput output) throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya);
        int followUpEnd = FOLLOW_UP + FOLLOW_UP_QUOTE.length();
        int frameEnd = FRAME + FRAME_QUOTE.length();
        List<ExtractionOutput.ProposedTask> answer = new ArrayList<>();
        // 0: valid.
        answer.add(task("follow_up_appointment", FOLLOW_UP, followUpEnd, FOLLOW_UP_QUOTE));
        // 1: UTF-16 offsets — one past the emoji, so the span no longer quotes the note.
        answer.add(task("equipment", FRAME + 1, frameEnd + 1, FRAME_QUOTE));
        // 2: past the end of the note.
        answer.add(task("equipment", FRAME, NOTE.codePointCount(0, NOTE.length()) + 5, FRAME_QUOTE));
        // 3: reversed.
        answer.add(task("equipment", frameEnd, FRAME, FRAME_QUOTE));
        // 4: right span, paraphrased quote.
        answer.add(task("equipment", FRAME, frameEnd, "Arrange a walker before discharge."));
        // 5–8: kinds outside the allowed list, including the plan's own catch-all and a case-variant.
        answer.add(task("other", FRAME, frameEnd, FRAME_QUOTE));
        answer.add(task("medication_change", FRAME, frameEnd, FRAME_QUOTE));
        answer.add(task("EQUIPMENT", FRAME, frameEnd, FRAME_QUOTE));
        answer.add(task("", FRAME, frameEnd, FRAME_QUOTE));
        // 9: the same task again.
        answer.add(task("follow_up_appointment", FOLLOW_UP, followUpEnd, FOLLOW_UP_QUOTE));
        // 10: valid, a different kind for the other line.
        answer.add(task("equipment", FRAME, frameEnd, FRAME_QUOTE));
        when(provider.extract(any())).thenReturn(new ExtractionOutput(answer));

        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("succeeded"))
                .andExpect(jsonPath("$.proposalCount").value(2))
                .andExpect(jsonPath("$.rejectedCount").value(9))
                .andExpect(jsonPath("$.rejectionCodes", contains("1:quote_mismatch", "2:span_out_of_range",
                        "3:span_out_of_range", "4:quote_mismatch", "5:unsupported_kind", "6:unsupported_kind",
                        "7:unsupported_kind", "8:unsupported_kind", "9:duplicate")));

        mvc.perform(get(CASE_008 + "/proposals").session(maya))
                .andExpect(jsonPath("$.items[*].kind", contains("follow_up_appointment", "equipment")))
                .andExpect(jsonPath("$.items[*].status", contains("pending", "pending")))
                .andExpect(jsonPath("$.items[*].source.start", contains(FOLLOW_UP, FRAME)))
                .andExpect(jsonPath("$.items[*].source.end", contains(followUpEnd, frameEnd)));
        planUntouched();

        // The model was told which kinds it may use; the plan's catch-all is not among them.
        ArgumentCaptor<ExtractionProvider.Request> request = ArgumentCaptor.forClass(ExtractionProvider.Request.class);
        verify(provider).extract(request.capture());
        assertThat(request.getValue().allowedKinds()).containsExactlyElementsOf(ExtractableTaskKinds.codes())
                .doesNotContain("other");
        assertThat(request.getValue().prompt()).contains("<<<NOTE\n" + NOTE);

        // Refused items are logged as counts; the paraphrase and the bad kinds are not stored or logged.
        assertThat(output.getAll()).contains("proposals=2 rejected=9")
                .doesNotContain("Arrange a walker", "medication_change", "Bergkvist");
    }

    @Test
    void aFullQueueFailsTheJobWithoutCallingTheModel() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        String documentId = upload(maya);
        doThrow(new RejectedExecutionException("pool full")).when(executor).execute(any());

        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("failed"))
                .andExpect(jsonPath("$.failureCode").value(ExtractionService.QUEUE_FULL));
        verify(provider, never()).extract(any());
        planUntouched();

        // The queue frees up: the same version can be read again.
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any());
        when(provider.extract(any())).thenReturn(new ExtractionOutput(List.of()));
        start(maya, documentId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("succeeded"))
                .andExpect(jsonPath("$.proposalCount").value(0));
    }
}
