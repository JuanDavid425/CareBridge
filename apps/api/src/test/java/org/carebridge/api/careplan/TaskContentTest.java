package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TaskContentTest {

    private static final TaskContent BASE = new TaskContent(TaskKind.EDUCATION, "Inhaler technique",
            "Show the spacer.", TaskAudience.PATIENT, LocalDate.of(2026, 3, 10), null, TaskStatus.TODO, null);

    @Test
    void hashIsStableAndHex() {
        assertThat(BASE.sha256()).matches("[0-9a-f]{64}").isEqualTo(new TaskContent(TaskKind.EDUCATION,
                "Inhaler technique", "Show the spacer.", TaskAudience.PATIENT, LocalDate.of(2026, 3, 10), null,
                TaskStatus.TODO, null).sha256());
    }

    @Test
    void everyFieldChangesTheHash() {
        UUID someone = UUID.randomUUID();
        assertThat(BASE.withFields(TaskKind.OTHER, BASE.title(), BASE.instructions(), BASE.audience(),
                BASE.dueDate()).sha256()).isNotEqualTo(BASE.sha256());
        assertThat(BASE.withFields(BASE.kind(), "Inhaler", BASE.instructions(), BASE.audience(), BASE.dueDate())
                .sha256()).isNotEqualTo(BASE.sha256());
        assertThat(BASE.withFields(BASE.kind(), BASE.title(), BASE.instructions(), BASE.audience(),
                BASE.dueDate().plusDays(1)).sha256()).isNotEqualTo(BASE.sha256());
        assertThat(BASE.withAssignee(someone).sha256()).isNotEqualTo(BASE.sha256());
        assertThat(BASE.withStatus(TaskStatus.CANCELLED, "x").sha256()).isNotEqualTo(BASE.sha256());
    }

    @Test
    void textCannotImitateAFieldBoundary() {
        TaskContent a = BASE.withFields(BASE.kind(), "A", "B", BASE.audience(), BASE.dueDate());
        TaskContent b = BASE.withFields(BASE.kind(), "A\ninstructions=1:B", "", BASE.audience(), BASE.dueDate());
        assertThat(a.sha256()).isNotEqualTo(b.sha256());
    }

    @Test
    void changedFieldsUseApiNamesInAFixedOrder() {
        TaskContent next = BASE.withFields(BASE.kind(), "Spacer use", BASE.instructions(), TaskAudience.CAREGIVER,
                BASE.dueDate()).withAssignee(UUID.randomUUID());
        assertThat(next.changedFrom(BASE)).containsExactly("title", "audience", "assigneeId");
        assertThat(BASE.changedFrom(BASE)).isEmpty();
    }
}
