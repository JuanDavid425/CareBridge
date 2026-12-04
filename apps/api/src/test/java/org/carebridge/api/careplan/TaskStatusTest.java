package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TaskStatusTest {

    @Test
    void onlyTheDocumentedMovesAreAllowed() {
        List<String> allowed = new ArrayList<>();
        for (TaskStatus from : TaskStatus.values()) {
            for (TaskStatus to : TaskStatus.values()) {
                if (from.canMoveTo(to)) {
                    allowed.add(from.code() + "->" + to.code());
                }
            }
        }
        assertThat(allowed).containsExactlyInAnyOrder("todo->in_progress", "todo->cancelled",
                "in_progress->done", "in_progress->cancelled");
    }

    @Test
    void doneAndCancelledAreFinal() {
        assertThat(TaskStatus.DONE.isFinal()).isTrue();
        assertThat(TaskStatus.CANCELLED.isFinal()).isTrue();
        assertThat(TaskStatus.DONE.next()).isEmpty();
        assertThat(TaskStatus.TODO.isFinal()).isFalse();
    }

    @Test
    void parsesWireValuesOnly() {
        assertThat(TaskStatus.parse(" in_progress ")).contains(TaskStatus.IN_PROGRESS);
        assertThat(TaskStatus.parse("IN_PROGRESS")).isEmpty();
        assertThat(TaskStatus.parse(null)).isEmpty();
        assertThat(TaskKind.parse("medication_review")).contains(TaskKind.MEDICATION_REVIEW);
        assertThat(TaskAudience.parse("care_team")).contains(TaskAudience.CARE_TEAM);
    }
}
