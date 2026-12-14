package org.carebridge.api.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Task report through the real filter chain. Case 008 (unit 01) has Maya and Okafor on its care
 * team, Case 011 (unit 01) has nobody, Case 021 (unit 02) has Chen. Tasks are written straight
 * into the plan store so they can be overdue on the fixed test day.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TaskReportApiTest {

    private static final String REPORT = "/api/v1/reports/tasks";
    private static final LocalDate TODAY = LocalDate.ofInstant(TestIdentityConfig.NOW, ZoneOffset.UTC);
    private static final UUID MAYA = InMemoryIdentityStore.idOf("maya.coordinator");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryCarePlanStore plans;

    private final ObjectMapper json = new ObjectMapper();

    private UUID overdueUnassigned;
    private UUID overdueAssigned;
    private UUID formulaTitle;
    private UUID laterUnassigned;

    @BeforeEach
    void seed() {
        cases.reset();
        plans.reset();
        overdueUnassigned = task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Call the patient", -3, null,
                TaskStatus.TODO);
        overdueAssigned = task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Review medicines", -1, MAYA,
                TaskStatus.IN_PROGRESS);
        formulaTitle = task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "=HYPERLINK(\"http://x.test\",\"open\")",
                -2, null, TaskStatus.TODO);
        laterUnassigned = task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Deliver walker", 5, null,
                TaskStatus.TODO);
        task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Book visit", 5, MAYA, TaskStatus.TODO);
        task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Finished long ago", -9, null, TaskStatus.DONE);
        task(TestCases.CASE_008.caseId(), TestCases.UNIT_01, "Dropped", -9, null, TaskStatus.CANCELLED);
        task(TestCases.CASE_011.caseId(), TestCases.UNIT_01, "Not Maya's case", -4, null, TaskStatus.TODO);
        task(TestCases.CASE_021.caseId(), TestCases.UNIT_02, "Other unit", -4, null, TaskStatus.TODO);
    }

    private UUID task(UUID caseId, UUID unitId, String title, int dueInDays, UUID assignee, TaskStatus status) {
        TaskContent content = new TaskContent(TaskKind.HOME_CARE, title, "", TaskAudience.CARE_TEAM,
                TODAY.plusDays(dueInDays), assignee, status, status == TaskStatus.CANCELLED ? "Not needed." : null);
        return plans.createTask(caseId, unitId, content, MAYA).id();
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

    private JsonNode read(MockHttpSession session, String query) throws Exception {
        String body = mvc.perform(get(REPORT + query).session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private static List<String> ids(JsonNode view) {
        List<String> ids = new ArrayList<>();
        view.get("items").forEach(item -> ids.add(item.get("taskId").asText()));
        return ids;
    }

    @Test
    void coordinatorSeesOpenTasksOfHerCasesThatNeedFollowUp() throws Exception {
        mvc.perform(get(REPORT).session(signIn("maya.coordinator")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOf").value(TODAY.toString()))
                .andExpect(jsonPath("$.kind").value("attention"))
                .andExpect(jsonPath("$.counts.overdue").value(3))
                .andExpect(jsonPath("$.counts.unassigned").value(3))
                .andExpect(jsonPath("$.counts.attention").value(4))
                .andExpect(jsonPath("$.items[*].taskId").value(contains(overdueUnassigned.toString(),
                        formulaTitle.toString(), overdueAssigned.toString(), laterUnassigned.toString())))
                .andExpect(jsonPath("$.items[0].case.reference").value("DEMO-CASE-008"))
                .andExpect(jsonPath("$.items[0].daysOverdue").value(3))
                .andExpect(jsonPath("$.items[0].overdue").value(true))
                .andExpect(jsonPath("$.items[0].unassigned").value(true))
                .andExpect(jsonPath("$.items[0].assigneeName").value(nullValue()))
                .andExpect(jsonPath("$.items[2].assigneeName").isNotEmpty())
                .andExpect(jsonPath("$.items[3].daysOverdue").value(0))
                .andExpect(jsonPath("$.items[0].instructions").doesNotExist())
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void kindNarrowsTheListButNotTheCounts() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode overdue = read(maya, "?kind=overdue");
        assertThat(ids(overdue)).containsExactly(overdueUnassigned.toString(), formulaTitle.toString(),
                overdueAssigned.toString());
        assertThat(overdue.get("counts").get("attention").asInt()).isEqualTo(4);
        assertThat(ids(read(maya, "?kind=unassigned"))).containsExactly(overdueUnassigned.toString(),
                formulaTitle.toString(), laterUnassigned.toString());
    }

    @Test
    void pagesFollowTheCursorWithoutRepeatsOrGaps() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode first = read(maya, "?limit=3");
        assertThat(ids(first)).hasSize(3);
        String cursor = first.get("nextCursor").asText();
        JsonNode second = read(maya, "?limit=3&cursor=" + cursor);
        assertThat(ids(second)).containsExactly(laterUnassigned.toString());
        assertThat(second.get("nextCursor").isNull()).isTrue();
        List<String> all = new ArrayList<>(ids(first));
        all.addAll(ids(second));
        assertThat(all).containsExactlyElementsOf(ids(read(maya, "")));
    }

    @Test
    void otherUnitsAndOtherCareTeamsStayOut() throws Exception {
        JsonNode chen = read(signIn("chen.coordinator"), "");
        assertThat(chen.get("items")).hasSize(1);
        assertThat(chen.get("items").get(0).get("title").asText()).isEqualTo("Other unit");
        assertThat(chen.get("counts").get("attention").asInt()).isEqualTo(1);

        JsonNode okafor = read(signIn("okafor.reviewer"), "");
        assertThat(ids(okafor)).hasSize(4).doesNotContain(chen.get("items").get(0).get("taskId").asText());
    }

    @Test
    void coordinatorWithNoCasesGetsAnEmptyReport() throws Exception {
        mvc.perform(get(REPORT).session(signIn("leaving.coordinator")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.counts.attention").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"alvarez.patient", "alvarez.caregiver", "lee.admin"})
    void rolesWithoutTheReportPermissionAreRefused(String handle) throws Exception {
        MockHttpSession session = signIn(handle);
        mvc.perform(get(REPORT).session(session)).andExpect(status().isForbidden());
        mvc.perform(get(REPORT + "/export").session(session)).andExpect(status().isForbidden());
    }

    @Test
    void signedOutRequestsAreRefused() throws Exception {
        mvc.perform(get(REPORT)).andExpect(status().isUnauthorized());
        mvc.perform(get(REPORT + "/export")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"?kind=late", "?limit=0", "?limit=101", "?limit=ten", "?cursor=bm9wZQ",
            "?cursor=" + "dDF-MjAyNi0wMy0wMX5ub3QtYS11dWlk"})
    void badParametersAreRefused(String query) throws Exception {
        mvc.perform(get(REPORT + query).session(signIn("maya.coordinator")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid_parameter"));
    }

    @Test
    void exportIsASpreadsheetSafeAttachment() throws Exception {
        MvcResult result = mvc.perform(get(REPORT + "/export?kind=overdue").session(signIn("maya.coordinator")))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"carebridge-tasks-overdue-" + TODAY + ".csv\""))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(TaskReportController.ROWS_HEADER, "3"))
                .andExpect(header().string(TaskReportController.TRUNCATED_HEADER, "false"))
                .andReturn();
        String csv = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(4);
        assertThat(lines[0]).isEqualTo("\"case_reference\",\"care_unit\",\"case_status\",\"task_title\","
                + "\"task_kind\",\"audience\",\"task_status\",\"due_date\",\"days_overdue\",\"assignee\",\"needs\"");
        assertThat(lines[1]).contains("\"Call the patient\"", "\"" + TODAY.minusDays(3) + "\"", "\"3\"",
                "\"overdue unassigned\"");
        assertThat(lines[2]).contains("\"'=HYPERLINK(\"\"http://x.test\"\",\"\"open\"\")\"");
        assertThat(csv).doesNotContain("Finished long ago", "Dropped", "Not Maya's case", "Other unit");
    }

    @Test
    void emptyExportStillHasItsHeader() throws Exception {
        MvcResult result = mvc.perform(get(REPORT + "/export").session(signIn("leaving.coordinator")))
                .andExpect(status().isOk())
                .andExpect(header().string(TaskReportController.ROWS_HEADER, "0"))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .startsWith("\"case_reference\"").hasLineCount(1);
    }
}
