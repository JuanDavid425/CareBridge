package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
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
import java.util.UUID;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.TestCases;
import org.carebridge.api.testsupport.TestIdentityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
 * Care-plan task endpoints through the real filter chain with in-memory stores. Case 008 (unit 01,
 * open, discharged in two days) has Maya (coordinator) and Okafor (reviewer) on its care team;
 * Case 011 has nobody assigned; Case 021 (unit 02, Chen) is in review.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CarePlanApiTest {

    private static final String PLAN_008 = "/api/v1/cases/" + TestCases.CASE_008.caseId() + "/plan";
    private static final String PLAN_011 = "/api/v1/cases/" + TestCases.CASE_011.caseId() + "/plan";
    private static final String PLAN_021 = "/api/v1/cases/" + TestCases.CASE_021.caseId() + "/plan";
    private static final LocalDate TODAY = LocalDate.ofInstant(TestIdentityConfig.NOW, java.time.ZoneOffset.UTC);
    /** Case 008 is discharged two days from "today". */
    private static final LocalDate DISCHARGE_008 = TODAY.plusDays(2);
    private static final UUID OKAFOR = InMemoryIdentityStore.idOf("okafor.reviewer");
    private static final UUID CHEN = InMemoryIdentityStore.idOf("chen.coordinator");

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

    private static String taskJson(String title, LocalDate due) {
        return """
                {"kind": "follow_up_appointment", "title": "%s", "instructions": "Book the clinic visit.",
                 "audience": "patient", "dueDate": "%s"}
                """.formatted(title, due);
    }

    private ResultActions createTask(MockHttpSession session, String plan, String body) throws Exception {
        return mvc.perform(post(plan + "/tasks").with(csrf()).session(session)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode newTask(MockHttpSession session) throws Exception {
        String body = createTask(session, PLAN_008, taskJson("Book follow-up visit", DISCHARGE_008.plusDays(7)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private ResultActions write(MockHttpSession session, String method, String url, String ifMatch, String body)
            throws Exception {
        var builder = switch (method) {
            case "PATCH" -> patch(url);
            case "PUT" -> put(url);
            default -> post(url);
        };
        builder.with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON).content(body);
        if (ifMatch != null) {
            builder.header(HttpHeaders.IF_MATCH, ifMatch);
        }
        return mvc.perform(builder);
    }

    private static String taskUrl(JsonNode task) {
        return PLAN_008 + "/tasks/" + task.get("id").asText();
    }

    // ---- create and read ------------------------------------------------------------------------

    @Test
    void emptyPlanStartsAtRevisionZero() throws Exception {
        mvc.perform(get(PLAN_008).session(signIn("okafor.reviewer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.publishedVersion").value(nullValue()))
                .andExpect(jsonPath("$.tasks", hasSize(0)))
                .andExpect(jsonPath("$.canEdit").value(false));
    }

    @Test
    void coordinatorAddsTaskAndPlanRevisionMovesForward() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        createTask(maya, PLAN_008, taskJson("  Book   follow-up visit ", DISCHARGE_008.plusDays(7)))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v1\""))
                .andExpect(jsonPath("$.title").value("Book follow-up visit"))
                .andExpect(jsonPath("$.status").value("todo"))
                .andExpect(jsonPath("$.origin").value("manual"))
                .andExpect(jsonPath("$.allowedStatuses", contains("in_progress", "cancelled")))
                .andExpect(jsonPath("$.assignee").value(nullValue()));
        createTask(maya, PLAN_008, taskJson("Review medicines", DISCHARGE_008.plusDays(1)))
                .andExpect(status().isCreated());

        mvc.perform(get(PLAN_008).session(maya))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.tasks[*].title", contains("Review medicines", "Book follow-up visit")));
        // The reviewer reads the same plan but cannot change it.
        mvc.perform(get(PLAN_008).session(signIn("okafor.reviewer")))
                .andExpect(jsonPath("$.tasks", hasSize(2)))
                .andExpect(jsonPath("$.tasks[0].canEdit").value(false))
                .andExpect(jsonPath("$.tasks[0].allowedStatuses", hasSize(0)));
    }

    @Test
    void createdTaskIsAuditedWithContentHashOnly() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String events = mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].type").value("task_created"))
                .andExpect(jsonPath("$[0].taskVersion").value(1))
                .andExpect(jsonPath("$[0].planRevision").value(1))
                .andExpect(jsonPath("$[0].beforeSha256").value(nullValue()))
                .andExpect(jsonPath("$[0].actor").value("maya.coordinator (DEMO)"))
                .andReturn().getResponse().getContentAsString();
        assertThat(events).doesNotContain("Book follow-up visit").doesNotContain("Book the clinic visit");
        assertThat(json.readTree(events).get(0).get("afterSha256").asText()).matches("[0-9a-f]{64}");
        assertThat(task.get("version").asInt()).isEqualTo(1);
    }

    @Test
    void onlyTheCaseCoordinatorMayAddTasks() throws Exception {
        String body = taskJson("Book follow-up visit", DISCHARGE_008.plusDays(7));
        createTask(signIn("okafor.reviewer"), PLAN_008, body).andExpect(status().isForbidden());
        createTask(signIn("chen.coordinator"), PLAN_008, body).andExpect(status().isForbidden());
        createTask(signIn("alvarez.patient"), PLAN_008, body).andExpect(status().isForbidden());
        createTask(signIn("lee.admin"), PLAN_008, body).andExpect(status().isForbidden());
        // Same unit but not on the care team of Case 011.
        createTask(signIn("maya.coordinator"), PLAN_011, body).andExpect(status().isForbidden());
        createTask(signIn("maya.coordinator"), "/api/v1/cases/" + UUID.randomUUID() + "/plan", body)
                .andExpect(status().isNotFound());
        assertThat(plans.plan(TestCases.CASE_008.caseId()).tasks()).isEmpty();
    }

    @Test
    void patientsDoNotSeeTheDraftPlan() throws Exception {
        newTask(signIn("maya.coordinator"));
        mvc.perform(get(PLAN_008).session(signIn("alvarez.patient"))).andExpect(status().isForbidden());
        mvc.perform(get(PLAN_008 + "/events").session(signIn("alvarez.caregiver"))).andExpect(status().isForbidden());
    }

    @Test
    void invalidTasksAreRefusedFieldByField() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        createTask(maya, PLAN_008, """
                {"kind": "surgery", "title": "x", "audience": "neighbour", "dueDate": "%s"}
                """.formatted(DISCHARGE_008.minusDays(1)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.kind").exists())
                .andExpect(jsonPath("$.error.fields.audience").exists())
                .andExpect(jsonPath("$.error.fields.dueDate").value("A task cannot be due before discharge."));
        createTask(maya, PLAN_008, taskJson("Too late", DISCHARGE_008.plusDays(91)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.dueDate").value("Use a date within 90 days of discharge."));
        createTask(maya, PLAN_008, """
                {"kind": "education", "title": "No date", "audience": "patient"}
                """)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.dueDate").exists());
        createTask(maya, PLAN_008, """
                {"kind": "education", "title": "Bell\\u0007", "instructions": "a\\u0000b", "audience": "patient",
                 "dueDate": "%s"}
                """.formatted(DISCHARGE_008))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.title").exists())
                .andExpect(jsonPath("$.error.fields.instructions").exists());
        // Chen works in unit 02: not assignable on a unit 01 case.
        createTask(maya, PLAN_008, """
                {"kind": "home_care", "title": "Home visit", "audience": "care_team", "dueDate": "%s",
                 "assigneeId": "%s"}
                """.formatted(DISCHARGE_008, CHEN))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.assigneeId").exists());
        assertThat(plans.plan(TestCases.CASE_008.caseId()).revision()).isZero();
    }

    @Test
    void plansInReviewAreFrozen() throws Exception {
        createTask(signIn("chen.coordinator"), PLAN_021, taskJson("Book follow-up visit", TODAY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_in_review"));
        mvc.perform(get(PLAN_021).session(signIn("chen.coordinator")))
                .andExpect(jsonPath("$.canEdit").value(false));
    }

    // ---- edits and revision checks -----------------------------------------------------------

    @Test
    void editsNeedTheCurrentTaskVersion() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String edit = "{\"title\": \"Book cardiology visit\", \"dueDate\": \"%s\"}".formatted(DISCHARGE_008.plusDays(10));

        write(maya, "PATCH", taskUrl(task), null, edit)
                .andExpect(status().isPreconditionRequired());
        write(maya, "PATCH", taskUrl(task), "\"v1\"", edit)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""))
                .andExpect(jsonPath("$.title").value("Book cardiology visit"));
        // A second tab still on v1.
        write(maya, "PATCH", taskUrl(task), "\"v1\"", "{\"title\": \"Something else\"}")
                .andExpect(status().isPreconditionFailed())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""))
                .andExpect(jsonPath("$.error.code").value("stale_version"));

        mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[1].type").value("task_updated"))
                .andExpect(jsonPath("$[1].changedFields", contains("title", "dueDate")))
                .andExpect(jsonPath("$[1].taskVersion").value(2))
                .andExpect(jsonPath("$[1].planRevision").value(2));
        JsonNode events = json.readTree(mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andReturn().getResponse().getContentAsString());
        assertThat(events.get(1).get("beforeSha256").asText()).isEqualTo(events.get(0).get("afterSha256").asText());
        assertThat(events.get(1).get("afterSha256").asText()).isNotEqualTo(events.get(1).get("beforeSha256").asText());
    }

    @Test
    void anEditThatChangesNothingWritesNothing() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        write(maya, "PATCH", taskUrl(task), "\"v1\"", "{\"title\": \" Book follow-up  visit \"}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v1\""));
        assertThat(plans.events(TestCases.CASE_008.caseId())).hasSize(1);
        assertThat(plans.plan(TestCases.CASE_008.caseId()).revision()).isEqualTo(1);
    }

    @Test
    void tasksOfAnotherCaseAreNotFound() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String foreign = PLAN_021 + "/tasks/" + task.get("id").asText();
        mvc.perform(get(foreign).session(signIn("chen.coordinator"))).andExpect(status().isNotFound());
        mvc.perform(get(PLAN_008 + "/tasks/" + UUID.randomUUID()).session(maya)).andExpect(status().isNotFound());
        // Outside the care team the answer is the shared 403, whether the task exists or not.
        mvc.perform(get(taskUrl(task)).session(signIn("chen.coordinator"))).andExpect(status().isForbidden());
    }

    // ---- assignment ----------------------------------------------------------------------------

    @Test
    void coordinatorAssignsAndUnassigns() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        mvc.perform(get(PLAN_008 + "/assignees").session(maya))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].displayName", hasItems("maya.coordinator (DEMO)", "okafor.reviewer (DEMO)")))
                .andExpect(jsonPath("$[*].displayName", not(hasItem("chen.coordinator (DEMO)"))));

        write(maya, "PUT", taskUrl(task) + "/assignee", "\"v1\"", "{\"assigneeId\": \"%s\"}".formatted(OKAFOR))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""))
                .andExpect(jsonPath("$.assignee.id").value(OKAFOR.toString()))
                .andExpect(jsonPath("$.assignee.displayName").value("okafor.reviewer (DEMO)"));
        write(maya, "PUT", taskUrl(task) + "/assignee", "\"v2\"", "{\"assigneeId\": \"%s\"}".formatted(CHEN))
                .andExpect(status().isUnprocessableEntity());
        write(maya, "PUT", taskUrl(task) + "/assignee", "\"v2\"", "{\"assigneeId\": null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignee").value(nullValue()))
                .andExpect(jsonPath("$.version").value(3));
        mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andExpect(jsonPath("$[1].type").value("task_assigned"))
                .andExpect(jsonPath("$[1].changedFields", contains("assigneeId")))
                .andExpect(jsonPath("$[2].type").value("task_assigned"));
    }

    @Test
    void reviewersCannotAssign() throws Exception {
        JsonNode task = newTask(signIn("maya.coordinator"));
        MockHttpSession okafor = signIn("okafor.reviewer");
        write(okafor, "PUT", taskUrl(task) + "/assignee", "\"v1\"", "{\"assigneeId\": \"%s\"}".formatted(OKAFOR))
                .andExpect(status().isForbidden());
        mvc.perform(get(PLAN_008 + "/assignees").session(okafor)).andExpect(status().isForbidden());
    }

    // ---- status ------------------------------------------------------------------------------

    @Test
    void taskMovesThroughItsLifecycle() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String url = taskUrl(task) + "/status";
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"done\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("invalid_transition"));
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"in_progress\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedStatuses", contains("done", "cancelled")));
        write(maya, "POST", url, "\"v2\"", "{\"status\": \"done\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("done"))
                .andExpect(jsonPath("$.completedAt").exists())
                .andExpect(jsonPath("$.allowedStatuses", hasSize(0)))
                .andExpect(jsonPath("$.canEdit").value(false));

        write(maya, "PATCH", taskUrl(task), "\"v3\"", "{\"title\": \"Changed afterwards\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("task_closed"));
        write(maya, "POST", url, "\"v3\"", "{\"status\": \"cancelled\", \"reason\": \"Too late\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("invalid_transition"));
        mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andExpect(jsonPath("$[1].fromStatus").value("todo"))
                .andExpect(jsonPath("$[1].toStatus").value("in_progress"))
                .andExpect(jsonPath("$[2].fromStatus").value("in_progress"))
                .andExpect(jsonPath("$[2].toStatus").value("done"))
                .andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    void cancellingNeedsAReason() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String url = taskUrl(task) + "/status";
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"cancelled\", \"reason\": \"   \"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.fields.reason").exists());
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"cancelled\", \"reason\": \"Duplicate of the clinic task\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cancelled"))
                .andExpect(jsonPath("$.statusReason").value("Duplicate of the clinic task"));
        String events = mvc.perform(get(PLAN_008 + "/events").session(maya))
                .andReturn().getResponse().getContentAsString();
        assertThat(events).doesNotContain("Duplicate of the clinic task").contains("statusReason");
    }

    @ParameterizedTest
    @ValueSource(strings = {"todo", "proposed", "approved", ""})
    void unknownOrBackwardTargetsAreRefused(String target) throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        int expected = target.isEmpty() ? 422 : "todo".equals(target) ? 409 : 422;
        write(maya, "POST", taskUrl(task) + "/status", "\"v1\"", "{\"status\": \"%s\"}".formatted(target))
                .andExpect(status().is(expected));
        assertThat(plans.findTask(TestCases.CASE_008.caseId(), UUID.fromString(task.get("id").asText()))
                .orElseThrow().version()).isEqualTo(1);
    }

    @Test
    void staleStatusMoveGetsTheReloadPromptFirst() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode task = newTask(maya);
        String url = taskUrl(task) + "/status";
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"in_progress\"}").andExpect(status().isOk());
        // The other tab saw "todo" and tries the same move.
        write(maya, "POST", url, "\"v1\"", "{\"status\": \"in_progress\"}")
                .andExpect(status().isPreconditionFailed());
    }
}
