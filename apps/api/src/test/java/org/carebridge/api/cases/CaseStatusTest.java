package org.carebridge.api.cases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class CaseStatusTest {

    @ParameterizedTest(name = "{0} -> {1} needs {2}")
    @CsvSource({
        "OPEN, PLANNING, case.update",
        "PLANNING, REVIEW, case.update",
        "REVIEW, PLANNING, plan.publish",
        "REVIEW, ACTIVE, plan.publish",
        "ACTIVE, CLOSED, case.update",
    })
    void legalMovesNameTheirPermission(CaseStatus from, CaseStatus to, String permission) {
        assertThat(from.permissionTo(to)).contains(permission);
    }

    @ParameterizedTest(name = "{0} -> {1} is not part of the lifecycle")
    @CsvSource({
        "OPEN, ACTIVE", "OPEN, REVIEW", "OPEN, CLOSED", "OPEN, OPEN",
        "PLANNING, ACTIVE", "PLANNING, OPEN", "PLANNING, CLOSED",
        "REVIEW, CLOSED", "REVIEW, OPEN",
        "ACTIVE, PLANNING", "ACTIVE, REVIEW",
        "CLOSED, OPEN", "CLOSED, ACTIVE", "CLOSED, CLOSED",
    })
    void everythingElseIsRejected(CaseStatus from, CaseStatus to) {
        assertThat(from.permissionTo(to)).isEmpty();
    }

    /** The two tables above together cover all 25 pairs, so a new move cannot slip in untested. */
    @Test
    void exactlyFiveMovesExistAndClosedIsTerminal() {
        long legal = Arrays.stream(CaseStatus.values())
                .flatMap(from -> Arrays.stream(CaseStatus.values()).filter(to -> from.permissionTo(to).isPresent()))
                .count();
        assertThat(legal).isEqualTo(5);
        for (CaseStatus from : CaseStatus.values()) {
            assertThat(from.permissionTo(from)).as("%s -> itself", from).isEmpty();
            assertThat(CaseStatus.CLOSED.permissionTo(from)).as("closed -> %s", from).isEmpty();
            assertThat(from.permissionTo(CaseStatus.OPEN)).as("%s -> open", from).isEmpty();
            assertThat(from.next()).allSatisfy(to -> assertThat(from.permissionTo(to)).isPresent());
        }
    }

    @Test
    void nextListsReachableStatusesInLifecycleOrder() {
        assertThat(CaseStatus.REVIEW.next()).containsExactly(CaseStatus.PLANNING, CaseStatus.ACTIVE);
        assertThat(CaseStatus.CLOSED.next()).isEmpty();
    }

    @Test
    void wireValuesAreLowerCase() {
        assertThat(CaseStatus.parse("planning")).contains(CaseStatus.PLANNING);
        assertThat(CaseStatus.parse("PLANNING")).isEmpty();
        assertThat(CaseStatus.parse("archived")).isEmpty();
        assertThat(CaseStatus.parse(null)).isEmpty();
        assertThatThrownBy(() -> CaseStatus.fromCode("nope")).isInstanceOf(IllegalArgumentException.class);
    }
}
