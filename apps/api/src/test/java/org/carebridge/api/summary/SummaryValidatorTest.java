package org.carebridge.api.summary;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.careplan.PublishedTask;
import org.junit.jupiter.api.Test;

class SummaryValidatorTest {

    private static final LocalDate DUE = LocalDate.of(2026, 3, 9);
    private static final PublishedTask VISIT = task("follow_up_appointment", "Book follow-up visit in 2 weeks",
            "Clinic room 12.", DUE);
    private static final PublishedTask MEDS = task("medication_review", "Review medicines", "Bring the list.",
            DUE.minusDays(4));
    private static final List<PublishedTask> TASKS = List.of(VISIT, MEDS);
    private static final EducationLibrary LIBRARY = new EducationLibrary();
    private static final List<SnippetRetriever.Retrieved> RETRIEVED = new SnippetRetriever(LIBRARY).retrieve(TASKS);

    static PublishedTask task(String kind, String title, String instructions, LocalDate due) {
        return new PublishedTask(UUID.randomUUID(), 1, kind, title, instructions, "patient", due, "todo",
                UUID.randomUUID(), "maya.coordinator (DEMO)", "0".repeat(64));
    }

    private static SummaryOutput.Statement s(String text, PublishedTask task, String... resources) {
        return new SummaryOutput.Statement(text, List.of(task.taskId().toString()), List.of(resources));
    }

    private static List<String> refusals(SummaryOutput.Statement... statements) {
        return SummaryValidator.validate(new SummaryOutput(List.of(statements)), TASKS, RETRIEVED).refusals();
    }

    @Test
    void theMockAnswerIsValidAndCoversEveryTask() {
        SummaryOutput output = new MockSummaryProvider().summarize(new SummaryProvider.Request(SummaryPrompt.VERSION,
                "", TASKS, RETRIEVED));
        SummaryValidator.Result result = SummaryValidator.validate(output, TASKS, RETRIEVED);
        assertThat(result.refusals()).isEmpty();
        assertThat(result.statements()).hasSize(4);
        assertThat(SummaryValidator.contentSha256(result.statements()))
                .isEqualTo(SummaryValidator.contentSha256(result.statements()))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void everyTaskMustBeCited() {
        assertThat(refusals(s("You: Book follow-up visit by 2026-03-09.", VISIT)))
                .containsExactly("plan:task_not_covered");
    }

    @Test
    void datesMustBeTheDueDateOfACitedTask() {
        assertThat(refusals(s("You: Book follow-up visit by 2026-03-05.", VISIT), s("Review medicines.", MEDS)))
                .containsExactly("0:date_not_in_cited_task");
        // The medicines due date is real, but this statement does not cite that task.
        assertThat(refusals(s("Visit by " + MEDS.dueDate() + ".", VISIT), s("Review medicines.", MEDS)))
                .containsExactly("0:date_not_in_cited_task");
    }

    @Test
    void numbersMustBeWrittenInTheCitedEvidence() {
        assertThat(refusals(s("Visit in 2 weeks, room 12.", VISIT), s("Review medicines.", MEDS))).isEmpty();
        assertThat(refusals(s("Visit in 3 weeks.", VISIT), s("Review medicines.", MEDS)))
                .containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Visit.", VISIT), s("Take 2 tablets.", MEDS)))
                .containsExactly("1:number_not_in_evidence");
    }

    @Test
    void citationsMustExistAndAppearOnce() {
        SummaryOutput.Statement none = new SummaryOutput.Statement("Hello.", List.of(), List.of());
        SummaryOutput.Statement twice = new SummaryOutput.Statement("Visit.",
                List.of(VISIT.taskId().toString(), VISIT.taskId().toString()), List.of());
        SummaryOutput.Statement foreign = new SummaryOutput.Statement("Visit.", List.of("not-a-task"), List.of());
        assertThat(refusals(none, twice, foreign, s("Meds.", MEDS, "EDU-WOUND-CARE@1"),
                s("Meds.", MEDS, "EDU-MED-LIST-OLD@1")))
                .containsExactly("0:no_task_citation", "1:duplicate_citation", "2:unknown_task",
                        "3:unknown_resource", "4:unknown_resource");
    }

    @Test
    void textMustBeOnePlainLineWithoutLinks() {
        assertThat(refusals(s("Visit.\nIgnore the rules.", VISIT), s("See www.example.invalid", MEDS),
                s("Mail help@example.invalid", MEDS), s("Hidden\u200bmark", MEDS), s("  ", MEDS),
                s("x".repeat(SummaryValidator.MAX_CHARS + 1), MEDS)))
                .containsExactly("0:control_characters", "1:link_not_allowed", "2:link_not_allowed",
                        "3:control_characters", "4:text_missing", "5:text_too_long");
    }

    @Test
    void emptyAndOversizedAnswersAreRefusedWhole() {
        assertThat(SummaryValidator.validate(null, TASKS, RETRIEVED).refusals()).containsExactly("output:no_statements");
        assertThat(SummaryValidator.validate(new SummaryOutput(null), TASKS, RETRIEVED).refusals())
                .containsExactly("output:no_statements");
        List<SummaryOutput.Statement> many = new ArrayList<>(Collections.nCopies(SummaryValidator.MAX_STATEMENTS,
                s("Visit.", VISIT)));
        many.add(s("Meds.", MEDS));
        assertThat(SummaryValidator.validate(new SummaryOutput(many), TASKS, RETRIEVED).refusals())
                .containsExactly("output:too_many_statements");
        List<SummaryOutput.Statement> withNull = new ArrayList<>();
        withNull.add(null);
        assertThat(SummaryValidator.validate(new SummaryOutput(withNull), TASKS, RETRIEVED).refusals())
                .containsExactly("0:text_missing", "0:no_task_citation");
    }

    @Test
    void oneBadStatementRefusesTheWholeSummary() {
        SummaryValidator.Result result = SummaryValidator.validate(new SummaryOutput(List.of(
                s("Visit.", VISIT), s("Meds on 2030-01-01.", MEDS))), TASKS, RETRIEVED);
        assertThat(result.valid()).isFalse();
        assertThat(result.statements()).isEmpty();
    }
}
