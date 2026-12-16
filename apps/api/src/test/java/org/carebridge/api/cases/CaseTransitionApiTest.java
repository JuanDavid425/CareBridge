package org.carebridge.api.cases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.carebridge.api.testsupport.InMemoryCarePlanStore;
import org.carebridge.api.testsupport.InMemoryCaseStore;
import org.carebridge.api.testsupport.InMemoryIdentityStore;
import org.carebridge.api.testsupport.TestCases;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Refused writes leave no trace: every move outside the lifecycle, every stale or forbidden write
 * keeps the case, its version and its history exactly as they were. Also covers two people (or two
 * tabs) working from the same version of Case 008 (Maya coordinates, Okafor reviews).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CaseTransitionApiTest {

    private static final UUID CASE_ID = TestCases.CASE_008.caseId();
    private static final String CASE_008 = "/api/v1/cases/" + CASE_ID;

    /** Legal path from open; the first {@code ordinal()} steps reach each status. */
    private static final List<CaseStatus> PATH = List.of(
            CaseStatus.PLANNING, CaseStatus.REVIEW, CaseStatus.ACTIVE, CaseStatus.CLOSED);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private InMemoryCaseStore store;

    @Autowired
    private InMemoryCarePlanStore plans;

    private MockHttpSession maya;
    private MockHttpSession okafor;

    @BeforeEach
    void signInBoth() throws Exception {
        store.reset();
        plans.reset();
        maya = signIn("maya.coordinator");
        okafor = signIn("okafor.reviewer");
    }

    private MockHttpSession signIn(String handle) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"handle\": \"%s\", \"password\": \"%s\"}"
                                .formatted(handle, InMemoryIdentityStore.PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private ResultActions move(MockHttpSession session, int version, CaseStatus to) throws Exception {
        return mvc.perform(post(CASE_008 + "/status").session(session).with(csrf())
                .header(HttpHeaders.IF_MATCH, CaseETags.of(version))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"" + to.code() + "\"}"));
    }

    private ResultActions edit(MockHttpSession session, int version, String body) throws Exception {
        return mvc.perform(patch(CASE_008).session(session).with(csrf())
                .header(HttpHeaders.IF_MATCH, CaseETags.of(version))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Walks Case 008 to {@code target} along the lifecycle with whoever may make each move. */
    private void walkTo(CaseStatus target) throws Exception {
        for (int i = 0; i < target.ordinal(); i++) {
            CaseStatus to = PATH.get(i);
            if (to == CaseStatus.ACTIVE) {
                publish();
            }
            move(to == CaseStatus.ACTIVE ? okafor : maya, i + 1, to).andExpect(status().isOk());
        }
    }

    /** Activation needs a published plan; an empty one is enough for lifecycle tests. */
    private void publish() {
        if (plans.publications(CASE_ID).isEmpty()) {
            plans.publishEmpty(CASE_ID, InMemoryIdentityStore.idOf("okafor.reviewer"));
        }
    }

    private record Snapshot(CaseStatus status, int version, int events, String summary) {
    }

    private Snapshot snapshot() {
        DischargeCase c = store.findById(CASE_ID).orElseThrow();
        return new Snapshot(c.status(), c.version(), store.events(CASE_ID).size(), c.summary());
    }

    static Stream<Arguments> movesOutsideTheLifecycle() {
        return Arrays.stream(CaseStatus.values()).flatMap(from -> Arrays.stream(CaseStatus.values())
                .filter(to -> from.permissionTo(to).isEmpty())
                .map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest(name = "{0} -> {1} is refused and leaves no trace")
    @MethodSource("movesOutsideTheLifecycle")
    void movesOutsideTheLifecycleAreRefusedWithoutSideEffects(CaseStatus from, CaseStatus to) throws Exception {
        walkTo(from);
        Snapshot before = snapshot();
        assertThat(before.status()).isEqualTo(from);

        for (MockHttpSession who : List.of(maya, okafor)) {
            move(who, before.version(), to)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("invalid_transition"))
                    .andExpect(jsonPath("$.error.message").value(
                            "A case in " + from.code() + " cannot move to " + to.code() + "."));
        }

        assertThat(snapshot()).isEqualTo(before);
        mvc.perform(get(CASE_008).session(maya))
                .andExpect(header().string(HttpHeaders.ETAG, CaseETags.of(before.version())));
    }

    @Test
    void movesOutsideTheLifecycleCoverTwentyPairs() {
        assertThat(movesOutsideTheLifecycle()).hasSize(20);
    }

    @Test
    void forbiddenAndStaleMovesWriteNoEvent() throws Exception {
        Snapshot before = snapshot();
        move(okafor, 1, CaseStatus.PLANNING).andExpect(status().isForbidden());
        move(maya, 7, CaseStatus.PLANNING)
                .andExpect(status().isPreconditionFailed())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v1\""));
        edit(maya, 9, "{\"summary\": \"Too new.\"}").andExpect(status().isPreconditionFailed());
        edit(okafor, 1, "{\"summary\": \"Not my role.\"}").andExpect(status().isForbidden());
        edit(maya, 1, "{\"followUpDue\": \"2025-01-01\"}").andExpect(status().isUnprocessableEntity());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void anEditInOneTabMakesTheOtherTabsStatusChangeStale() throws Exception {
        // Both tabs loaded v1. Tab A saves an edit first.
        edit(maya, 1, "{\"summary\": \"Pharmacy call booked (invented).\"}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""));
        // Tab B still shows v1: the move is refused with the current ETag, nothing is written.
        move(maya, 1, CaseStatus.PLANNING)
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("stale_version"))
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""));
        assertThat(snapshot()).isEqualTo(new Snapshot(CaseStatus.OPEN, 2, 2, "Pharmacy call booked (invented)."));
        // After reloading, the same move goes through and keeps the edit.
        move(maya, 2, CaseStatus.PLANNING).andExpect(status().isOk());
        assertThat(snapshot()).isEqualTo(new Snapshot(CaseStatus.PLANNING, 3, 3, "Pharmacy call booked (invented)."));
    }

    @Test
    void aStatusChangeInOneTabMakesTheOtherTabsEditStale() throws Exception {
        move(maya, 1, CaseStatus.PLANNING).andExpect(status().isOk());
        edit(maya, 1, "{\"summary\": \"Written on the old screen.\"}")
                .andExpect(status().isPreconditionFailed())
                .andExpect(header().string(HttpHeaders.ETAG, "\"v2\""));
        assertThat(snapshot()).isEqualTo(new Snapshot(CaseStatus.PLANNING, 2, 2, ""));
    }

    /**
     * A reviewer who missed a decision made elsewhere gets the reload prompt (412), not
     * "cannot move" for a status their screen never showed.
     */
    @Test
    void aSecondDecisionOnTheSameReviewIsStaleNotInvalid() throws Exception {
        walkTo(CaseStatus.REVIEW);
        publish();
        move(okafor, 3, CaseStatus.ACTIVE).andExpect(status().isOk());
        move(okafor, 3, CaseStatus.PLANNING)
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("stale_version"))
                .andExpect(header().string(HttpHeaders.ETAG, "\"v4\""));
        assertThat(snapshot()).isEqualTo(new Snapshot(CaseStatus.ACTIVE, 4, 4, ""));
        mvc.perform(get(CASE_008 + "/events").session(maya))
                .andExpect(jsonPath("$[3].fromStatus").value("review"))
                .andExpect(jsonPath("$[3].toStatus").value("active"))
                .andExpect(jsonPath("$[3].actor").value("okafor.reviewer (DEMO)"))
                .andExpect(jsonPath("$[3].version").value(4));
    }

    /** ADR 0002: patients only ever see approved plans, so a case cannot go live without one. */
    @Test
    void aCaseWithoutAPublishedPlanCannotBeActivated() throws Exception {
        walkTo(CaseStatus.REVIEW);
        Snapshot before = snapshot();
        move(okafor, 3, CaseStatus.ACTIVE)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("plan_not_published"))
                .andExpect(jsonPath("$.error.message").value("Publish the care plan before activating the case."));
        assertThat(snapshot()).isEqualTo(before);

        // Sending the case back for changes needs no publication.
        move(okafor, 3, CaseStatus.PLANNING).andExpect(status().isOk());
        move(maya, 4, CaseStatus.REVIEW).andExpect(status().isOk());
        publish();
        move(okafor, 5, CaseStatus.ACTIVE).andExpect(status().isOk());
    }

    /** The permission check comes first: a coordinator learns nothing about the plan's state. */
    @Test
    void theRoleIsCheckedBeforeThePublication() throws Exception {
        walkTo(CaseStatus.REVIEW);
        move(maya, 3, CaseStatus.ACTIVE).andExpect(status().isForbidden());
        assertThat(snapshot().status()).isEqualTo(CaseStatus.REVIEW);
    }

    @Test
    void closingRacesWithAnEditFromAnOlderScreen() throws Exception {
        walkTo(CaseStatus.ACTIVE);
        move(maya, 4, CaseStatus.CLOSED).andExpect(status().isOk());
        // The edit was started on v4; whatever the order of checks, nothing lands on a closed case.
        edit(maya, 4, "{\"summary\": \"After closing.\"}").andExpect(status().is4xxClientError());
        edit(maya, 5, "{\"summary\": \"After closing.\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("case_closed"));
        assertThat(snapshot()).isEqualTo(new Snapshot(CaseStatus.CLOSED, 5, 5, ""));
    }
}
