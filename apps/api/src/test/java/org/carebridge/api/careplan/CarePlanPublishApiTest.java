package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.TestCases;
import org.carebridge.api.testsupport.TestIdentityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Publishing a care plan: only the case's reviewer, only in review, only the revision they looked
 * at, and only tasks that are ready. Case 008 (unit 01, open) has Maya (coordinator) and Okafor
 * (reviewer) on its care team.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CarePlanPublishApiTest {

    private static final String CASE_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId();
    private static final String PLAN_008 = CASE_008 + "/plan";
    private static final LocalDate DISCHARGE_008 =
            LocalDate.ofInstant(TestIdentityConfig.NOW, ZoneOffset.UTC).plusDays(2);
    private static final UUID MAYA = InMemoryIdentityStore.idOf("maya.coordinator");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryCarePlanStore plans;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void reset() {
        cases.reset();
        plans.reset();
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

    private JsonNode addTask(MockHttpSession maya, String title, UUID assignee) throws Exception {
        String body = """
                {"kind": "follow_up_appointment", "title": "%s", "instructions": "Book the clinic visit.",
                 "audience": "patient", "dueDate": "%s"%s}
                """.formatted(title, DISCHARGE_008.plusDays(7),
                assignee == null ? "" : ", \"assigneeId\": \"%s\"".formatted(assignee));
        String created = mvc.perform(post(PLAN_008 + "/tasks").with(csrf()).session(maya)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(created);
    }

    /** Moves case 008 through the lifecycle as Maya, reading the case version first each time. */
    private void moveCase(MockHttpSession maya, String... targets) throws Exception {
        for (String target : targets) {
            String etag = mvc.perform(get(CASE_008).session(maya)).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
            mvc.perform(post(CASE_008 + "/status").with(csrf()).session(maya).header(HttpHeaders.IF_MATCH, etag)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"%s\"}".formatted(target)))
                    .andExpect(status().isOk());
        }
    }

    private int revision(MockHttpSession session) throws Exception {
        return json.readTree(mvc.perform(get(PLAN_008).session(session)).andReturn().getResponse().getContentAsString())
                .get("revision").asInt();
    }

    private ResultActions publish(MockHttpSession session, Object revision) throws Exception {
        return mvc.perform(post(PLAN_008 + "/publish").with(csrf()).session(session)
                .contentType(MediaType.APPLICATION_JSON).content("{\"planRevision\": %s}".formatted(revision)));
    }

    @Test
    void reviewerPublishesTheRevisionTheyReviewed() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = addTask(maya, "Book follow-up visit", MAYA);
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        mvc.perform(get(PLAN_008).session(okafor))
                .andExpect(jsonPath("$.publishStatus").value("never_published"))
                .andExpect(jsonPath("$.canPublish").value(true));
        mvc.perform(get(PLAN_008).session(maya))
                .andExpect(jsonPath("$.canPublish").value(false));
        int revision = revision(okafor);

        publish(okafor, revision)
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, PLAN_008 + "/publications/1"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.planRevision").value(revision))
                .andExpect(jsonPath("$.reviewer.displayName").value("okafor.reviewer (DEMO)"))
                .andExpect(jsonPath("$.taskCount").value(1))
                .andExpect(jsonPath("$.tasks[0].id").value(task.get("id").asText()))
                .andExpect(jsonPath("$.tasks[0].version").value(1))
                .andExpect(jsonPath("$.tasks[0].assignee.displayName").value("maya.coordinator (DEMO)"))
                .andExpect(jsonPath("$.snapshotSha256").value(matchesPattern("[0-9a-f]{64}")));

        mvc.perform(get(PLAN_008).session(maya))
                .andExpect(jsonPath("$.publishStatus").value("published"))
                .andExpect(jsonPath("$.publishedVersion").value(1))
                .andExpect(jsonPath("$.publishedRevision").value(revision))
                .andExpect(jsonPath("$.revision").value(revision));
        mvc.perform(get(PLAN_008).session(okafor)).andExpect(jsonPath("$.canPublish").value(false));
        mvc.perform(get(PLAN_008 + "/publications").session(maya))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].tasks").doesNotExist());
        mvc.perform(get(PLAN_008 + "/publications/1").session(maya))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tasks[0].title").value("Book follow-up visit"));
        mvc.perform(get(PLAN_008 + "/publications/2").session(maya))
                .andExpect(status().isNotFound());
        JsonNode events = json.readTree(mvc.perform(get(PLAN_008 + "/events").session(okafor))
                .andReturn().getResponse().getContentAsString());
        JsonNode last = events.get(events.size() - 1);
        assertThat(last.get("type").asText()).isEqualTo("plan_published");
        assertThat(last.get("taskId").isNull()).isTrue();
        assertThat(last.get("planRevision").asInt()).isEqualTo(revision);
        assertThat(last.get("actor").asText()).isEqualTo("okafor.reviewer (DEMO)");
    }

    @Test
    void theSameRevisionIsPublishedOnce() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        addTask(maya, "Book follow-up visit", MAYA);
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        int revision = revision(okafor);
        publish(okafor, revision).andExpect(status().isCreated());
        publish(okafor, revision)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("already_published"));
        mvc.perform(get(PLAN_008 + "/publications").session(okafor)).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void aStaleRevisionIsRefusedAndNothingIsStored() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        addTask(maya, "Book follow-up visit", MAYA);
        addTask(maya, "Review medicines", MAYA);
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        int revision = revision(okafor);
        publish(okafor, revision - 1)
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.ETAG, "\"r" + revision + "\""))
                .andExpect(jsonPath("$.error.code").value("stale_plan_revision"));
        publish(okafor, revision + 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("stale_plan_revision"));
        mvc.perform(get(PLAN_008 + "/publications").session(okafor)).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get(PLAN_008).session(okafor)).andExpect(jsonPath("$.publishStatus").value("never_published"));
    }

    @Test
    void openTasksNeedAnAssigneeAndCancelledTasksAreLeftOut() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode unassigned = addTask(maya, "Arrange home visit", null);
        JsonNode cancelled = addTask(maya, "Duplicate visit", null);
        mvc.perform(post(PLAN_008 + "/tasks/" + cancelled.get("id").asText() + "/status").with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"cancelled\", \"reason\": \"Duplicate\"}"))
                .andExpect(status().isOk());
        addTask(maya, "Book follow-up visit", MAYA);
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        int revision = revision(okafor);

        publish(okafor, revision)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_incomplete"))
                .andExpect(jsonPath("$.error.fields", hasKey("tasks." + unassigned.get("id").asText() + ".assigneeId")))
                .andExpect(jsonPath("$.error.fields", not(hasKey("tasks." + cancelled.get("id").asText()
                        + ".assigneeId"))));

        // Back to planning, assign, review again: the cancelled task stays out of the snapshot.
        mvc.perform(post(CASE_008 + "/status").with(csrf()).session(okafor)
                        .header(HttpHeaders.IF_MATCH, mvc.perform(get(CASE_008).session(okafor)).andReturn()
                                .getResponse().getHeader(HttpHeaders.ETAG))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"planning\"}"))
                .andExpect(status().isOk());
        mvc.perform(put(PLAN_008 + "/tasks/" + unassigned.get("id").asText() + "/assignee").with(csrf())
                        .session(maya).header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assigneeId\": \"%s\"}".formatted(MAYA)))
                .andExpect(status().isOk());
        moveCase(maya, "review");
        publish(okafor, revision(okafor))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.taskCount").value(2))
                .andExpect(jsonPath("$.tasks[*].title", not(hasItem("Duplicate visit"))));
    }

    @Test
    void aPlanWithNothingToPublishIsRefused() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        mvc.perform(get(PLAN_008).session(okafor)).andExpect(jsonPath("$.canPublish").value(false));
        publish(okafor, 0).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields", hasKey("planRevision")));
        publish(okafor, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_empty"));
        publish(okafor, "null").andExpect(status().isUnprocessableEntity());
    }

    @Test
    void onlyTheCasesReviewerPublishesAndOnlyInReview() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        addTask(maya, "Book follow-up visit", MAYA);
        MockHttpSession okafor = signIn("okafor.reviewer");
        publish(okafor, revision(okafor))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_not_in_review"));
        mvc.perform(get(PLAN_008).session(okafor)).andExpect(jsonPath("$.canPublish").value(false));

        moveCase(maya, "planning", "review");
        int revision = revision(okafor);
        for (String handle : new String[] {"maya.coordinator", "chen.coordinator", "lee.admin", "alvarez.patient"}) {
            publish(signIn(handle), revision)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden"));
        }
        mvc.perform(post(PLAN_008 + "/publish").session(okafor)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"planRevision\": %d}".formatted(revision)))
                .andExpect(status().isForbidden());
        mvc.perform(get(PLAN_008 + "/publications").session(okafor)).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void editsAfterPublicationAreShownAsUnpublishedChanges() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = addTask(maya, "Book follow-up visit", MAYA);
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        int revision = revision(okafor);
        publish(okafor, revision).andExpect(status().isCreated());
        moveCase(okafor, "active");

        mvc.perform(patch(PLAN_008 + "/tasks/" + task.get("id").asText()).with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dueDate\": \"%s\"}".formatted(DISCHARGE_008.plusDays(10))))
                .andExpect(status().isOk());
        mvc.perform(get(PLAN_008).session(okafor))
                .andExpect(jsonPath("$.publishStatus").value("changed_since_publication"))
                .andExpect(jsonPath("$.revision").value(revision + 1))
                .andExpect(jsonPath("$.publishedRevision").value(revision))
                .andExpect(jsonPath("$.canPublish").value(true));
        mvc.perform(get(PLAN_008 + "/publications/1").session(okafor))
                .andExpect(jsonPath("$.tasks[0].dueDate").value(DISCHARGE_008.plusDays(7).toString()));
        publish(okafor, revision + 1)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.tasks[0].dueDate").value(DISCHARGE_008.plusDays(10).toString()));
    }
}
