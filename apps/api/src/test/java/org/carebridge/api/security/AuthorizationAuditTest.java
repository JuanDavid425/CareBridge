package org.carebridge.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.identity.Role;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryDocumentStore;
import org.carebridge.api.testsupport.InMemoryExtractionStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.InMemoryPlanSummaryStore;
import org.carebridge.api.testsupport.TestCases;
import org.carebridge.api.testsupport.TestIdentityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Keeps docs/security/authorization-audit.md equal to the routes the API registers, then calls
 * every route signed out, as every role, and as care-team members who are not on the case's team.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthorizationAuditTest {

    private static final Path DOC = Path.of("..", "..", "docs", "security", "authorization-audit.md");
    private static final Pattern ROW = Pattern.compile(
            "^\\|\\s*(GET|POST|PUT|PATCH|DELETE)\\s*\\|\\s*(/\\S+)\\s*\\|\\s*([a-z-]+)\\s*\\|.*\\|$");
    private static final Pattern VARIABLE = Pattern.compile("\\{([A-Za-z]+)}");
    private static final LocalDate TODAY = LocalDate.ofInstant(TestIdentityConfig.NOW, ZoneOffset.UTC);
    private static final UUID MAYA = InMemoryIdentityStore.idOf("maya.coordinator");

    /** Signed-in callers and the role each one has. */
    private static final Map<String, Role> CALLERS = new LinkedHashMap<>();

    static {
        CALLERS.put("lee.admin", Role.ADMIN);
        CALLERS.put("alvarez.patient", Role.PATIENT);
        CALLERS.put("alvarez.caregiver", Role.CAREGIVER);
        CALLERS.put("maya.coordinator", Role.COORDINATOR);
        CALLERS.put("okafor.reviewer", Role.REVIEWER);
    }

    private static final Map<String, Set<Role>> GATES = Map.of(
            "admin", Set.of(Role.ADMIN),
            "care-team", Set.of(Role.COORDINATOR, Role.REVIEWER),
            "reviewer", Set.of(Role.REVIEWER),
            "portal", Set.of(Role.PATIENT, Role.CAREGIVER));

    /**
     * Bodies that pass bean validation, so a refused caller is refused by the case check rather
     * than by a 422 (validation runs before the controller asks for access).
     */
    private static final Map<String, String> BODIES = Map.of(
            "POST /api/v1/cases", "{\"careUnitId\": \"%s\", \"patientName\": \"Audit Probe\", \"ageBand\": \"60-69\", "
                    + "\"dischargeDate\": \"2026-03-03\", \"followUpDue\": \"2026-03-10\"}"
                    .formatted(TestCases.UNIT_01),
            "POST /api/v1/cases/{caseId}/status", "{\"status\": \"closed\"}",
            "POST /api/v1/cases/{caseId}/plan/tasks",
                    "{\"kind\": \"home_care\", \"title\": \"Probe\", \"audience\": \"care_team\"}",
            "POST /api/v1/cases/{caseId}/plan/tasks/{taskId}/status", "{\"status\": \"done\"}",
            "PATCH /api/v1/cases/{caseId}/plan/tasks/{taskId}", "{\"title\": \"Changed by a probe\"}",
            "PATCH /api/v1/cases/{caseId}", "{\"summary\": \"Changed by a probe\"}");

    record Route(String method, String path, String gate) {

        String key() {
            return method + " " + path;
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private InMemoryIdentityStore identities;

    @Autowired
    private InMemoryCaseStore cases;

    @Autowired
    private InMemoryCarePlanStore plans;

    @Autowired
    private InMemoryDocumentStore documents;

    @Autowired
    private InMemoryExtractionStore extractions;

    @Autowired
    private InMemoryPlanSummaryStore summaries;

    private UUID task008;

    @BeforeEach
    void seed() {
        cases.reset();
        plans.reset();
        documents.reset();
        extractions.reset();
        summaries.reset();
        task008 = plans.createTask(TestCases.CASE_008.caseId(), TestCases.UNIT_01,
                new TaskContent(TaskKind.HOME_CARE, "Call the patient", "", TaskAudience.CARE_TEAM,
                        TODAY.plusDays(2), null, TaskStatus.TODO, null), MAYA).id();
    }

    @AfterEach
    void restoreAccounts() {
        identities.restore("lee.admin", Role.ADMIN);
        identities.restore("maya.coordinator", Role.COORDINATOR);
    }

    private static List<Route> documentedRoutes() throws IOException {
        String doc = Files.readString(DOC, StandardCharsets.UTF_8);
        int start = doc.indexOf("<!-- routes:start -->");
        int end = doc.indexOf("<!-- routes:end -->");
        assertThat(start).as("routes markers in %s", DOC).isNotNegative();
        assertThat(end).isGreaterThan(start);
        List<Route> routes = new ArrayList<>();
        for (String line : doc.substring(start, end).split("\n")) {
            Matcher m = ROW.matcher(line.strip());
            if (m.matches()) {
                routes.add(new Route(m.group(1), m.group(2), m.group(3)));
            }
        }
        return routes;
    }

    /** Controller routes of the application itself; test-only probes and springdoc are left out. */
    private Set<String> registeredRoutes() {
        Set<String> routes = new TreeSet<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            if (!handler.getBeanType().getPackageName().startsWith("org.carebridge.api")) {
                return;
            }
            for (String path : info.getPatternValues()) {
                if (path.startsWith("/api/v1/test-only/")) {
                    continue;
                }
                info.getMethodsCondition().getMethods()
                        .forEach(method -> routes.add(method.name() + " " + path));
            }
        });
        return routes;
    }

    private String uri(Route route, UUID caseId) {
        Matcher m = VARIABLE.matcher(route.path());
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = switch (m.group(1)) {
                case "caseId" -> caseId.toString();
                case "careUnitId" -> TestCases.UNIT_01.toString();
                case "taskId" -> task008.toString();
                case "version" -> "1";
                default -> UUID.nameUUIDFromBytes(m.group(1).getBytes(StandardCharsets.UTF_8)).toString();
            };
            m.appendReplacement(out, value);
        }
        m.appendTail(out);
        return out.toString();
    }

    private MockHttpServletRequestBuilder call(Route route, UUID caseId) {
        if (route.path().matches(".*/documents(/\\{documentId}/versions)?")
                && route.method().equals("POST")) {
            // Multipart uploads: a valid synthetic note, so refusals come from the case check.
            return multipart(uri(route, caseId))
                    .file(new MockMultipartFile("file", "note.txt", "text/plain",
                            "SYNTHETIC note for the authorization audit.\n".getBytes(StandardCharsets.UTF_8)))
                    .param("kind", "discharge_summary").param("title", "Probe")
                    .header("If-Match", "\"v1\"").with(csrf());
        }
        MockHttpServletRequestBuilder builder = request(HttpMethod.valueOf(route.method()), uri(route, caseId));
        if (!route.method().equals("GET")) {
            builder.with(csrf()).contentType(MediaType.APPLICATION_JSON).header("If-Match", "\"v1\"")
                    .content(BODIES.getOrDefault(route.key(), "{}"));
        }
        return builder;
    }

    private MockHttpServletResponse send(Route route, UUID caseId, MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder builder = call(route, caseId);
        if (session != null) {
            builder.session(session);
        }
        return mvc.perform(builder).andReturn().getResponse();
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

    /** What a refused caller could have changed on a case, read straight from the stores. */
    private String caseState(UUID caseId) {
        return cases.findById(caseId).orElseThrow() + "|" + cases.events(caseId).size() + "|"
                + plans.plan(caseId) + "|" + plans.revision(caseId) + "|" + plans.findTask(caseId, task008)
                + "|" + documents.listForCase(caseId) + "|" + extractions.jobs(caseId) + "|"
                + summaries.list(caseId);
    }

    @Test
    void theDocumentListsEveryRouteTheApiRegisters() throws IOException {
        List<Route> documented = documentedRoutes();
        Set<String> keys = new TreeSet<>();
        documented.forEach(route -> assertThat(keys.add(route.key())).as("listed twice: %s", route.key()).isTrue());
        assertThat(keys).isEqualTo(registeredRoutes());
        assertThat(documented).allSatisfy(route -> assertThat(route.gate())
                .isIn("public", "signed-in", "admin", "care-team", "reviewer", "portal"));
    }

    @Test
    void signedOutCallersReachOnlyPublicRoutes() throws Exception {
        for (Route route : documentedRoutes()) {
            int status = send(route, TestCases.CASE_008.caseId(), null).getStatus();
            if (route.gate().equals("public")) {
                assertThat(status).as(route.key()).isNotIn(401, 403);
            } else {
                assertThat(status).as(route.key()).isEqualTo(401);
            }
        }
    }

    @Test
    void everyRoleIsHeldAtTheGatesItDoesNotPass() throws Exception {
        List<Route> routes = documentedRoutes();
        for (Map.Entry<String, Role> caller : CALLERS.entrySet()) {
            MockHttpSession session = signIn(caller.getKey());
            for (Route route : routes) {
                MockHttpServletResponse response = send(route, TestCases.CASE_008.caseId(), session);
                String what = caller.getKey() + " " + route.key();
                Set<Role> allowed = GATES.get(route.gate());
                if (allowed != null && !allowed.contains(caller.getValue())) {
                    assertThat(response.getStatus()).as(what).isEqualTo(403);
                    assertThat(response.getContentAsString()).as(what).contains("\"forbidden\"");
                } else {
                    assertThat(response.getStatus()).as(what).isNotEqualTo(401);
                }
            }
        }
    }

    @Test
    void careTeamMembersReadEverythingTheirPermissionsCover() throws Exception {
        // Maya coordinates Case 008: every read behind the care-team gate opens for her.
        MockHttpSession maya = signIn("maya.coordinator");
        for (Route route : documentedRoutes()) {
            if (route.method().equals("GET") && route.gate().equals("care-team")) {
                assertThat(send(route, TestCases.CASE_008.caseId(), maya).getStatus()).as(route.key())
                        .isIn(200, 404);
            }
        }
        // Okafor reviews it: the same, except two pickers only coordinators use.
        MockHttpSession okafor = signIn("okafor.reviewer");
        for (Route route : documentedRoutes()) {
            if (route.method().equals("GET") && Set.of("care-team", "reviewer").contains(route.gate())) {
                int status = send(route, TestCases.CASE_008.caseId(), okafor).getStatus();
                // The assignee picker needs task.assign, the unit's reviewer list case.create.
                if (route.path().endsWith("/plan/assignees") || route.path().endsWith("/reviewers")) {
                    assertThat(status).as(route.key()).isEqualTo(403);
                } else {
                    assertThat(status).as(route.key()).isIn(200, 404);
                }
            }
        }
    }

    @Test
    void careTeamMembersOfAnotherUnitAreRefusedEveryCaseRouteAndChangeNothing() throws Exception {
        UUID caseId = TestCases.CASE_008.caseId();
        String before = caseState(caseId);
        MockHttpSession chen = signIn("chen.coordinator");
        for (Route route : documentedRoutes()) {
            if (route.path().startsWith("/api/v1/cases/{caseId}") || route.path().startsWith("/api/v1/care-units/")) {
                assertThat(send(route, caseId, chen).getStatus()).as("chen " + route.key()).isIn(403, 404);
            }
        }
        assertThat(caseState(caseId)).isEqualTo(before);
    }

    @Test
    void unitMembershipWithoutACareTeamSeatOpensNoCaseRoute() throws Exception {
        // Case 011 is in Maya's unit, but nobody is on its care team yet.
        UUID caseId = TestCases.CASE_011.caseId();
        String before = cases.findById(caseId).orElseThrow() + "|" + cases.events(caseId).size() + "|"
                + plans.plan(caseId) + "|" + documents.listForCase(caseId);
        for (String handle : List.of("maya.coordinator", "okafor.reviewer")) {
            MockHttpSession session = signIn(handle);
            for (Route route : documentedRoutes()) {
                if (route.path().startsWith("/api/v1/cases/{caseId}")) {
                    assertThat(send(route, caseId, session).getStatus()).as(handle + " " + route.key())
                            .isIn(403, 404);
                }
            }
        }
        assertThat(cases.findById(caseId).orElseThrow() + "|" + cases.events(caseId).size() + "|"
                + plans.plan(caseId) + "|" + documents.listForCase(caseId)).isEqualTo(before);
    }

    @Test
    void aDeactivatedAdministratorLosesTheAdminRoutesAtOnce() throws Exception {
        MockHttpSession session = signIn("lee.admin");
        mvc.perform(get("/api/v1/admin/role-matrix").session(session)).andExpect(status().isOk());

        identities.deactivate("lee.admin");

        mvc.perform(get("/api/v1/admin/role-matrix").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthenticated"));
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void anAccountGivenAnotherRoleLosesItsOldRoutesAtOnce() throws Exception {
        MockHttpSession session = signIn("maya.coordinator");
        mvc.perform(get("/api/v1/me/units").session(session)).andExpect(status().isOk());

        identities.changeRole("maya.coordinator", Role.PATIENT);

        mvc.perform(get("/api/v1/me/units").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthenticated"));
        assertThat(session.isInvalid()).isTrue();

        identities.restore("maya.coordinator", Role.COORDINATOR);
        mvc.perform(get("/api/v1/me/units").session(signIn("maya.coordinator"))).andExpect(status().isOk());
    }

    @Test
    void anAccountGivenAnotherRoleCannotUseItsOldSessionForTheNewRoleEither() throws Exception {
        MockHttpSession session = signIn("maya.coordinator");

        identities.changeRole("maya.coordinator", Role.ADMIN);

        mvc.perform(get("/api/v1/admin/role-matrix").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/cases").session(session)).andExpect(status().isUnauthorized());
    }
}
