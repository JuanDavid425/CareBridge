package org.carebridge.api.portal;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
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
 * The patient portal shows linked accounts the latest published plan of case 008 and nothing else:
 * no draft tasks, no edits made after the publication, no cancelled tasks, and no staff fields.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PortalApiTest {

    private static final String PORTAL = "/api/v1/patient-portal/me/tasks";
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

    private JsonNode addTask(MockHttpSession maya, String title, int dueInDays) throws Exception {
        String body = """
                {"kind": "follow_up_appointment", "title": "%s", "instructions": "Call the clinic to book.",
                 "audience": "patient", "dueDate": "%s", "assigneeId": "%s"}
                """.formatted(title, DISCHARGE_008.plusDays(dueInDays), MAYA);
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

    private ResultActions portal(MockHttpSession session) throws Exception {
        return mvc.perform(get(PORTAL).session(session));
    }

    @Test
    void linkedAccountsSeeTheirCaseWithoutTasksUntilAPlanIsPublished() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        addTask(maya, "Book follow-up visit", 7);

        portal(signIn("alvarez.patient"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.role").value("patient"))
                .andExpect(jsonPath("$.notice").value(containsString("synthetic")))
                .andExpect(jsonPath("$.cases", hasSize(1)))
                .andExpect(jsonPath("$.cases[0].caseId").value(TestCases.CASE_008.caseId().toString()))
                .andExpect(jsonPath("$.cases[0].coordinator.displayName").value("maya.coordinator (DEMO)"))
                .andExpect(jsonPath("$.cases[0].plan").isEmpty())
                .andExpect(jsonPath("$.cases[0].tasks", hasSize(0)))
                // Staff-only case fields stay out of the portal.
                .andExpect(jsonPath("$.cases[0].summary").doesNotExist())
                .andExpect(jsonPath("$.cases[0].careTeam").doesNotExist())
                .andExpect(jsonPath("$.cases[0].patient").doesNotExist());
    }

    @Test
    void onlyTheLatestPublicationIsShownNeverLaterEditsOrDrafts() throws Exception {
        MockHttpSession maya = signIn("maya.coordinator");
        JsonNode later = addTask(maya, "Review medicines with pharmacist", 10);
        JsonNode sooner = addTask(maya, "Book follow-up visit", 5);
        JsonNode cancelled = addTask(maya, "Arrange walking frame", 3);
        mvc.perform(post(PLAN_008 + "/tasks/" + cancelled.get("id").asText() + "/status").with(csrf())
                        .session(maya).header(HttpHeaders.IF_MATCH, "\"v1\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"cancelled\", \"reason\": \"Not needed\"}"))
                .andExpect(status().isOk());
        moveCase(maya, "planning", "review");
        MockHttpSession okafor = signIn("okafor.reviewer");
        publish(okafor);
        moveCase(okafor, "active");

        // After publication the coordinator keeps working: a new draft task and an edit.
        addTask(maya, "Draft task the reviewer has not seen", 4);
        mvc.perform(patch(PLAN_008 + "/tasks/" + sooner.get("id").asText()).with(csrf()).session(maya)
                        .header(HttpHeaders.IF_MATCH, "\"v1\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\": \"Unapproved new title\"}"))
                .andExpect(status().isOk());

        for (String handle : new String[] {"alvarez.patient", "alvarez.caregiver"}) {
            portal(signIn(handle))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cases[0].status").value("active"))
                    .andExpect(jsonPath("$.cases[0].plan.version").value(1))
                    .andExpect(jsonPath("$.cases[0].plan.taskCount").value(2))
                    .andExpect(jsonPath("$.cases[0].plan.snapshotSha256").value(matchesPattern("[0-9a-f]{64}")))
                    .andExpect(jsonPath("$.cases[0].tasks", hasSize(2)))
                    .andExpect(jsonPath("$.cases[0].tasks[0].id").value(sooner.get("id").asText()))
                    .andExpect(jsonPath("$.cases[0].tasks[0].title").value("Book follow-up visit"))
                    .andExpect(jsonPath("$.cases[0].tasks[0].dueDate").value(DISCHARGE_008.plusDays(5).toString()))
                    .andExpect(jsonPath("$.cases[0].tasks[0].assignee.displayName").value("maya.coordinator (DEMO)"))
                    .andExpect(jsonPath("$.cases[0].tasks[0].assignee.id").doesNotExist())
                    .andExpect(jsonPath("$.cases[0].tasks[0].origin").doesNotExist())
                    .andExpect(jsonPath("$.cases[0].tasks[1].id").value(later.get("id").asText()));
        }
    }

    @Test
    void staffAndAnonymousCallersCannotUseThePortal() throws Exception {
        for (String handle : new String[] {"maya.coordinator", "okafor.reviewer", "lee.admin"}) {
            portal(signIn(handle))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("forbidden"));
        }
        mvc.perform(get(PORTAL)).andExpect(status().isUnauthorized());
    }

    @Test
    void portalAccountsCannotReachTheStaffPlanOrCaseEndpoints() throws Exception {
        MockHttpSession patient = signIn("alvarez.patient");
        mvc.perform(get(PLAN_008).session(patient)).andExpect(status().isForbidden());
        mvc.perform(get(PLAN_008 + "/publications").session(patient)).andExpect(status().isForbidden());
        mvc.perform(get(CASE_008 + "/proposals").session(patient)).andExpect(status().isForbidden());
    }
}
