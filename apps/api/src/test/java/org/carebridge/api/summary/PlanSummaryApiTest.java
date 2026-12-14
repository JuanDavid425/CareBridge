package org.carebridge.api.summary;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.InMemoryPlanSummaryStore;
import org.carebridge.api.testsupport.TestCases;
import org.carebridge.api.testsupport.TestIdentityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Plan summaries end to end on case 008 (unit 01): Maya (coordinator) asks for one, Okafor
 * (reviewer) accepts or rejects it. The provider is the mock unless a test scripts an answer.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PlanSummaryApiTest {

    private static final String CASE_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId();
    private static final String PLAN_008 = CASE_008 + "/plan";
    private static final String SUMMARIES = PLAN_008 + "/summaries";
    private static final LocalDate DISCHARGE_008 =
            LocalDate.ofInstant(TestIdentityConfig.NOW, ZoneOffset.UTC).plusDays(2);
    private static final UUID MAYA = InMemoryIdentityStore.idOf("maya.coordinator");

    /** Answers with the mock, or with a scripted output when one is set. */
    static final AtomicReference<java.util.function.Function<SummaryProvider.Request, SummaryOutput>> SCRIPT =
            new AtomicReference<>();

    @TestConfiguration
    static class ScriptedProvider {

        @Bean
        @Primary
        SummaryProvider scriptedSummaryProvider() {
            MockSummaryProvider mock = new MockSummaryProvider();
            return new SummaryProvider() {
                @Override
                public String name() {
                    return mock.name();
                }

                @Override
                public String model() {
                    return mock.model();
                }

                @Override
                public SummaryOutput summarize(Request request) {
                    var script = SCRIPT.get();
                    return script == null ? mock.summarize(request) : script.apply(request);
                }
            };
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryCarePlanStore plans;

    @Autowired
    private InMemoryPlanSummaryStore summaries;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void reset() {
        cases.reset();
        plans.reset();
        summaries.reset();
        SCRIPT.set(null);
    }

    @AfterEach
    void clearScript() {
        SCRIPT.set(null);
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

    private JsonNode addTask(MockHttpSession maya, String kind, String title, String instructions, int days)
            throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("kind", kind, "title", title,
                "instructions", instructions, "audience", "patient", "dueDate", DISCHARGE_008.plusDays(days).toString(),
                "assigneeId", MAYA.toString()));
        return json.readTree(mvc.perform(post(PLAN_008 + "/tasks").with(csrf()).session(maya)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
    }

    private void moveCase(MockHttpSession session, String... targets) throws Exception {
        for (String target : targets) {
            String etag = mvc.perform(get(CASE_008).session(session)).andReturn().getResponse()
                    .getHeader(HttpHeaders.ETAG);
            mvc.perform(post(CASE_008 + "/status").with(csrf()).session(session).header(HttpHeaders.IF_MATCH, etag)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"%s\"}".formatted(target)))
                    .andExpect(status().isOk());
        }
    }

    private void publish(MockHttpSession okafor) throws Exception {
        int revision = json.readTree(mvc.perform(get(PLAN_008).session(okafor)).andReturn().getResponse()
                .getContentAsString()).get("revision").asInt();
        mvc.perform(post(PLAN_008 + "/publish").with(csrf()).session(okafor)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"planRevision\": %d}".formatted(revision)))
                .andExpect(status().isCreated());
    }

    /** Two tasks published as version 1; returns them as created. */
    private List<JsonNode> publishedPlan(MockHttpSession maya, MockHttpSession okafor) throws Exception {
        JsonNode visit = addTask(maya, "follow_up_appointment", "Book follow-up visit",
                "Book the clinic visit with the ward.", 7);
        JsonNode meds = addTask(maya, "medication_review", "Review medicines with the pharmacist",
                "Bring the medicine list.", 3);
        moveCase(maya, "planning", "review");
        publish(okafor);
        return List.of(visit, meds);
    }

    private ResultActions generate(MockHttpSession session) throws Exception {
        return mvc.perform(post(SUMMARIES).with(csrf()).session(session));
    }

    private ResultActions decide(MockHttpSession session, String summaryId, String body) throws Exception {
        return mvc.perform(post(SUMMARIES + "/" + summaryId + "/decision").with(csrf()).session(session)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String accept(String sha) {
        return "{\"decision\": \"accept\", \"contentSha256\": \"%s\"}".formatted(sha);
    }

    @Test
    void coordinatorDraftsACitedSummaryOfThePublishedPlan() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        String meds = tasks.get(1).get("id").asText();

        JsonNode created = json.readTree(generate(maya)
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(SUMMARIES + "/")))
                .andExpect(jsonPath("$.created").value(true))
                .andExpect(jsonPath("$.summary.status").value("draft"))
                .andExpect(jsonPath("$.summary.stale").value(false))
                .andExpect(jsonPath("$.summary.version").value(1))
                .andExpect(jsonPath("$.summary.publicationVersion").value(1))
                .andExpect(jsonPath("$.summary.promptVersion").value(SummaryPrompt.VERSION))
                .andExpect(jsonPath("$.summary.libraryVersion").value(EducationLibrary.VERSION))
                .andExpect(jsonPath("$.summary.provider").value("mock"))
                .andExpect(jsonPath("$.summary.contentSha256").value(matchesPattern("[0-9a-f]{64}")))
                // Earliest due task first, then one statement per retrieved snippet.
                .andExpect(jsonPath("$.summary.statements", hasSize(4)))
                .andExpect(jsonPath("$.summary.statements[0].taskIds[0]").value(meds))
                .andExpect(jsonPath("$.summary.statements[0].text")
                        .value("You: Review medicines with the pharmacist by " + DISCHARGE_008.plusDays(3) + "."))
                .andExpect(jsonPath("$.summary.resources", hasSize(2)))
                .andExpect(jsonPath("$.summary.resources[0].ref").value("EDU-MED-LIST@2"))
                .andExpect(jsonPath("$.summary.statements[2].resourceIds[0]").value("EDU-MED-LIST@2"))
                .andExpect(jsonPath("$.summary.review").doesNotExist())
                .andReturn().getResponse().getContentAsString());

        // Asking again returns the same draft without calling the model.
        SCRIPT.set(r -> {
            throw new AssertionError("model called for an existing draft");
        });
        generate(maya).andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(false))
                .andExpect(jsonPath("$.summary.id").value(created.at("/summary/id").asText()));
        mvc.perform(get(SUMMARIES).session(okafor))
                .andExpect(jsonPath("$.canRequest").value(false))
                .andExpect(jsonPath("$.canReview").value(true))
                .andExpect(jsonPath("$.items", hasSize(1)));
        mvc.perform(get(SUMMARIES).session(maya))
                .andExpect(jsonPath("$.canRequest").value(true))
                .andExpect(jsonPath("$.canReview").value(false));
    }

    @Test
    void reviewerAcceptsTheSummaryTheyReadAndANewerOneSupersedesIt() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        JsonNode first = json.readTree(generate(maya).andReturn().getResponse().getContentAsString()).get("summary");
        String firstId = first.get("id").asText();

        decide(okafor, firstId, accept("0".repeat(64)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_mismatch"));
        decide(maya, firstId, accept(first.get("contentSha256").asText()))
                .andExpect(status().isForbidden());
        decide(okafor, firstId, accept(first.get("contentSha256").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.review.reviewer").value("okafor.reviewer (DEMO)"));
        decide(okafor, firstId, accept(first.get("contentSha256").asText()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_decided"));
        // An accepted summary of the current publication is reused too.
        generate(maya).andExpect(status().isOk()).andExpect(jsonPath("$.summary.id").value(firstId));

        // Publish again: the accepted summary is now stale, and the new draft supersedes it once accepted.
        moveCase(okafor, "active");
        mvc.perform(patch(PLAN_008 + "/tasks/" + tasks.get(0).get("id").asText()).with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dueDate\": \"%s\"}".formatted(DISCHARGE_008.plusDays(10))))
                .andExpect(status().isOk());
        publish(okafor);
        mvc.perform(get(SUMMARIES + "/" + firstId).session(maya))
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.stale").value(true));
        JsonNode second = json.readTree(generate(maya).andExpect(status().isCreated())
                .andExpect(jsonPath("$.summary.version").value(2))
                .andExpect(jsonPath("$.summary.publicationVersion").value(2))
                .andReturn().getResponse().getContentAsString()).get("summary");
        decide(okafor, second.get("id").asText(), accept(second.get("contentSha256").asText()))
                .andExpect(status().isOk());
        mvc.perform(get(SUMMARIES + "/" + firstId).session(maya))
                .andExpect(jsonPath("$.status").value("superseded"))
                .andExpect(jsonPath("$.supersededBy").value(second.get("id").asText()))
                .andExpect(jsonPath("$.review.reviewer").value("okafor.reviewer (DEMO)"));
    }

    @Test
    void aDraftOfAnOlderPublicationCannotBeAccepted() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        JsonNode draft = json.readTree(generate(maya).andReturn().getResponse().getContentAsString()).get("summary");
        moveCase(okafor, "active");
        mvc.perform(patch(PLAN_008 + "/tasks/" + tasks.get(1).get("id").asText()).with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\": \"Review medicines at the pharmacy\"}"))
                .andExpect(status().isOk());
        publish(okafor);

        decide(okafor, draft.get("id").asText(), accept(draft.get("contentSha256").asText()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_stale"));
        mvc.perform(get(SUMMARIES + "/" + draft.get("id").asText()).session(okafor))
                .andExpect(jsonPath("$.status").value("draft"))
                .andExpect(jsonPath("$.stale").value(true));
        // Rejecting a stale draft is still allowed, so it leaves the queue.
        decide(okafor, draft.get("id").asText(),
                "{\"decision\": \"reject\", \"contentSha256\": \"%s\", \"reason\": \"Plan changed.\"}"
                        .formatted(draft.get("contentSha256").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("rejected"))
                .andExpect(jsonPath("$.review.reason").value("Plan changed."));
    }

    @Test
    void aDraftOfAnOlderPublicationStaysBesideTheNewOneUntilRejected() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        JsonNode old = json.readTree(generate(maya).andReturn().getResponse().getContentAsString()).get("summary");
        moveCase(okafor, "active");
        mvc.perform(patch(PLAN_008 + "/tasks/" + tasks.get(0).get("id").asText()).with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dueDate\": \"%s\"}".formatted(DISCHARGE_008.plusDays(9))))
                .andExpect(status().isOk());
        publish(okafor);

        // The old draft is not reused for the new publication: a new one is written from version 2.
        JsonNode fresh = json.readTree(generate(maya).andExpect(status().isCreated())
                .andExpect(jsonPath("$.summary.publicationVersion").value(2))
                .andExpect(jsonPath("$.summary.statements[1].text")
                        .value("You: Book follow-up visit by " + DISCHARGE_008.plusDays(9) + "."))
                .andReturn().getResponse().getContentAsString()).get("summary");
        org.assertj.core.api.Assertions.assertThat(fresh.get("contentSha256").asText())
                .isNotEqualTo(old.get("contentSha256").asText());
        mvc.perform(get(SUMMARIES).session(okafor))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].stale".formatted(old.get("id").asText())).value(true))
                .andExpect(jsonPath("$.items[?(@.id == '%s')].stale".formatted(fresh.get("id").asText()))
                        .value(false));

        decide(okafor, old.get("id").asText(), accept(old.get("contentSha256").asText()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_stale"));
        decide(okafor, fresh.get("id").asText(), accept(fresh.get("contentSha256").asText()))
                .andExpect(status().isOk());
        // Accepting the new summary does not decide the stale draft for the reviewer.
        mvc.perform(get(SUMMARIES + "/" + old.get("id").asText()).session(okafor))
                .andExpect(jsonPath("$.status").value("draft"))
                .andExpect(jsonPath("$.stale").value(true));
        decide(okafor, old.get("id").asText(), accept(old.get("contentSha256").asText()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_stale"));
    }

    @Test
    void aSummaryWrittenWhileThePlanIsPublishedAgainIsNotStored() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        publishedPlan(maya, okafor);
        UUID caseId = TestCases.CASE_008.caseId();
        SCRIPT.set(r -> {
            // The reviewer publishes again while the model is still answering about version 1.
            plans.publish(caseId, InMemoryIdentityStore.idOf("okafor.reviewer"), p -> r.tasks());
            return new MockSummaryProvider().summarize(r);
        });
        generate(maya).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("summary_stale"));
        mvc.perform(get(SUMMARIES).session(maya)).andExpect(jsonPath("$.items", hasSize(0)));

        SCRIPT.set(null);
        generate(maya).andExpect(status().isCreated())
                .andExpect(jsonPath("$.summary.publicationVersion").value(2))
                .andExpect(jsonPath("$.summary.stale").value(false));
    }

    @Test
    void anAnswerThatLeavesOutAPublishedTaskIsRefusedWhole() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        String visit = tasks.get(0).get("id").asText();
        String meds = tasks.get(1).get("id").asText();
        SCRIPT.set(r -> new SummaryOutput(List.of(
                new SummaryOutput.Statement("You: Book follow-up visit.", List.of(visit), List.of()))));
        generate(maya).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.fields.refusals").value("plan:task_not_covered"));
        // Wound-care advice was never retrieved for this plan; follow-up advice was not retrieved for medicines.
        SCRIPT.set(r -> new SummaryOutput(List.of(
                new SummaryOutput.Statement("You: Book follow-up visit.", List.of(visit), List.of()),
                new SummaryOutput.Statement("Keep the dressing clean.", List.of(meds), List.of("EDU-WOUND-CARE@1")),
                new SummaryOutput.Statement("Bring your discharge letter.", List.of(meds),
                        List.of("EDU-FOLLOWUP-VISIT@1")))));
        generate(maya).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.fields.refusals").value("1:unknown_resource,2:resource_not_for_task"));
        mvc.perform(get(SUMMARIES).session(maya)).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void rejectNeedsAReasonAndADecision() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        publishedPlan(maya, okafor);
        JsonNode draft = json.readTree(generate(maya).andReturn().getResponse().getContentAsString()).get("summary");
        String sha = draft.get("contentSha256").asText();
        decide(okafor, draft.get("id").asText(), "{\"decision\": \"reject\", \"contentSha256\": \"%s\"}".formatted(sha))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.reason").exists());
        decide(okafor, draft.get("id").asText(), "{\"decision\": \"publish\", \"contentSha256\": \"%s\"}".formatted(sha))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.decision").exists());
        decide(okafor, UUID.randomUUID().toString(), accept(sha)).andExpect(status().isNotFound());
    }

    @Test
    void onlyAPublishedPlanIsSummarized() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        addTask(maya, "education", "Show how to use the inhaler", "Teach the technique.", 5);
        generate(maya).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_not_published"));
    }

    @Test
    void outsidersAndPortalAccountsAreRefused() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        publishedPlan(maya, okafor);
        generate(signIn("chen.coordinator")).andExpect(status().isForbidden());
        generate(okafor).andExpect(status().isForbidden());
        generate(signIn("alvarez.patient")).andExpect(status().isForbidden());
        mvc.perform(get(SUMMARIES).session(signIn("alvarez.caregiver"))).andExpect(status().isForbidden());
        mvc.perform(get(SUMMARIES).session(signIn("chen.coordinator"))).andExpect(status().isForbidden());
    }

    @Test
    void anUngroundedAnswerIsRefusedAndNothingIsStored() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        List<JsonNode> tasks = publishedPlan(maya, okafor);
        String visit = tasks.get(0).get("id").asText();
        String meds = tasks.get(1).get("id").asText();
        SCRIPT.set(r -> new SummaryOutput(List.of(
                new SummaryOutput.Statement("Take 40 mg twice a day.", List.of(meds), List.of()),
                new SummaryOutput.Statement("See https://example.invalid for more.", List.of(visit),
                        List.of("EDU-WOUND-CARE@1")),
                new SummaryOutput.Statement("Call us.", List.of(UUID.randomUUID().toString()), List.of()))));

        generate(maya).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("summary_output_invalid"))
                .andExpect(jsonPath("$.error.fields.refusals")
                        .value("0:number_not_in_evidence,1:link_not_allowed,1:unknown_resource,2:unknown_task"))
                .andExpect(jsonPath("$.error.message", not(containsString("40 mg"))));
        mvc.perform(get(SUMMARIES).session(maya)).andExpect(jsonPath("$.items", hasSize(0)));

        SCRIPT.set(r -> {
            throw new SummaryProviderException(SummaryProviderException.MODEL_UNAVAILABLE, "down");
        });
        generate(maya).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("model_unavailable"));
        SCRIPT.set(r -> {
            throw new IllegalStateException("parser crashed");
        });
        generate(maya).andExpect(status().isServiceUnavailable());
        mvc.perform(get(SUMMARIES).session(maya)).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void theModelOnlySeesThePublishedSnapshot() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        MockHttpSession okafor = signIn("okafor.reviewer");
        publishedPlan(maya, okafor);
        moveCase(okafor, "active");
        // A later, unpublished task must not reach the model.
        addTask(maya, "home_care", "Change the wound dressing", "Unpublished draft wording.", 4);
        AtomicReference<SummaryProvider.Request> seen = new AtomicReference<>();
        SCRIPT.set(r -> {
            seen.set(r);
            return new MockSummaryProvider().summarize(r);
        });
        generate(maya).andExpect(status().isCreated());
        org.assertj.core.api.Assertions.assertThat(seen.get().tasks()).hasSize(2);
        org.assertj.core.api.Assertions.assertThat(seen.get().prompt())
                .doesNotContain("Unpublished draft wording")
                .doesNotContain("EDU-WOUND-CARE");
    }
}
