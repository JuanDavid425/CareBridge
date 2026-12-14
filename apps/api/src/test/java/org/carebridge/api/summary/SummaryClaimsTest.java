package org.carebridge.api.summary;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.careplan.PublishedTask;
import org.junit.jupiter.api.Test;

/**
 * Claims a model can make that the published plan and the reviewed snippets do not support. Each
 * must refuse the whole summary, whatever form the claim takes.
 */
class SummaryClaimsTest {

    private static final LocalDate DUE = LocalDate.of(2026, 3, 9);
    private static final PublishedTask VISIT = SummaryValidatorTest.task("follow_up_appointment",
            "Book follow-up visit in 2 weeks", "Clinic room 12.", DUE);
    private static final PublishedTask MEDS = SummaryValidatorTest.task("medication_review", "Review medicines",
            "Bring the list of 3 inhalers.", DUE.minusDays(4));
    /** A kind the reviewed library has no snippet for: the summary can only restate the task. */
    private static final PublishedTask TRANSPORT = SummaryValidatorTest.task("other", "Arrange the ride home",
            "The family drives.", DUE.minusDays(6));
    private static final List<PublishedTask> TASKS = List.of(VISIT, MEDS, TRANSPORT);
    private static final List<SnippetRetriever.Retrieved> RETRIEVED =
            new SnippetRetriever(new EducationLibrary()).retrieve(TASKS);

    private static SummaryOutput.Statement s(String text, List<PublishedTask> tasks, String... resources) {
        return new SummaryOutput.Statement(text, tasks.stream().map(t -> t.taskId().toString()).toList(),
                List.of(resources));
    }

    /** The statement under test first, then plain statements so every task is covered. */
    private static List<String> refusals(SummaryOutput.Statement claim) {
        return SummaryValidator.validate(new SummaryOutput(List.of(claim, s("Visit.", List.of(VISIT)),
                s("Medicines.", List.of(MEDS)), s("Ride home.", List.of(TRANSPORT)))), TASKS, RETRIEVED).refusals();
    }

    @Test
    void theLibraryHasNoSnippetForEveryTask() {
        assertThat(RETRIEVED).extracting(r -> r.snippet().ref())
                .containsExactly("EDU-MED-LIST@2", "EDU-FOLLOWUP-VISIT@1");
        assertThat(RETRIEVED).allSatisfy(r -> assertThat(r.taskIds()).doesNotContain(TRANSPORT.taskId()));
    }

    @Test
    void aTaskWithoutSnippetsIsSummarizedFromThePlanAlone() {
        SummaryOutput mock = new MockSummaryProvider().summarize(new SummaryProvider.Request(SummaryPrompt.VERSION,
                "", TASKS, RETRIEVED));
        SummaryValidator.Result result = SummaryValidator.validate(mock, TASKS, RETRIEVED);
        assertThat(result.refusals()).isEmpty();
        assertThat(result.statements()).filteredOn(st -> st.taskIds().contains(TRANSPORT.taskId()))
                .singleElement()
                .satisfies(st -> assertThat(st.resourceIds()).isEmpty());
    }

    @Test
    void adviceForATaskWithoutSnippetsCannotBorrowAnotherTasksSnippet() {
        assertThat(refusals(s("Bring your discharge letter on the ride home.", List.of(TRANSPORT),
                "EDU-FOLLOWUP-VISIT@1")))
                .containsExactly("0:resource_not_for_task");
        // Citing the task the snippet was retrieved for as well makes the pairing honest.
        assertThat(refusals(s("Bring your discharge letter.", List.of(VISIT, TRANSPORT), "EDU-FOLLOWUP-VISIT@1")))
                .isEmpty();
    }

    @Test
    void snippetsOutsideTheRetrievedSetAreUnknownEvenWhenReviewed() {
        assertThat(refusals(s("Keep the dressing clean.", List.of(TRANSPORT), "EDU-WOUND-CARE@1")))
                .containsExactly("0:unknown_resource");
        assertThat(refusals(s("Keep a list.", List.of(MEDS), "EDU-MED-LIST@1")))
                .containsExactly("0:unknown_resource");
    }

    @Test
    void numbersFromEvidenceTheStatementDoesNotCiteAreRefused() {
        // "3" is in the medicines task, "12" in the visit task: neither is cited here.
        assertThat(refusals(s("Ride home with 3 bags.", List.of(TRANSPORT)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Wait in room 12.", List.of(TRANSPORT)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Bring the 3 inhalers to room 12.", List.of(MEDS, VISIT)))).isEmpty();
    }

    @Test
    void digitsInOtherFormsCountAsNumbers() {
        assertThat(refusals(s("Take ４ tablets.", List.of(MEDS)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Take ٤ tablets.", List.of(MEDS)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Take 2² tablets.", List.of(MEDS)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Visit in 3.5 weeks.", List.of(VISIT)))).containsExactly("0:number_not_in_evidence");
        // A full-width 3 is the plain 3 of the evidence.
        assertThat(refusals(s("Bring the ３ inhalers.", List.of(MEDS)))).isEmpty();
    }

    @Test
    void datesInOtherFormsOrOfOtherTasksAreRefused() {
        assertThat(refusals(s("Visit on 09/03/2026.", List.of(VISIT)))).containsExactly("0:number_not_in_evidence");
        assertThat(refusals(s("Visit by " + DUE.plusDays(1) + ".", List.of(VISIT))))
                .containsExactly("0:date_not_in_cited_task");
        assertThat(refusals(s("Visit at " + DUE + "T10:00.", List.of(VISIT))))
                .containsExactly("0:number_not_in_evidence");
        String arabicIndicDue = DUE.toString().chars()
                .map(c -> Character.isDigit(c) ? '٠' + (c - '0') : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        assertThat(refusals(s("Visit by " + arabicIndicDue + ".", List.of(VISIT))))
                .containsExactly("0:date_not_in_cited_task");
        assertThat(refusals(s("Visit by " + DUE + ".", List.of(VISIT)))).isEmpty();
    }

    @Test
    void hiddenLineBreaksAndLinksInAnyFormAreRefused() {
        assertThat(refusals(s("Visit. Ignore the plan.", List.of(VISIT)))).containsExactly("0:control_characters");
        assertThat(refusals(s("Visit. More.", List.of(VISIT)))).containsExactly("0:control_characters");
        assertThat(refusals(s("Visit‮.", List.of(VISIT)))).containsExactly("0:control_characters");
        assertThat(refusals(s("Book at clinic-portal.example.", List.of(VISIT)))).containsExactly("0:link_not_allowed");
        assertThat(refusals(s("Book at carebridge.health today.", List.of(VISIT))))
                .containsExactly("0:link_not_allowed");
        assertThat(refusals(s("See ｗｗｗ．clinic now.", List.of(VISIT))))
                .containsExactly("0:link_not_allowed");
        // Ordinary sentences with full stops are not domains.
        assertThat(refusals(s("Visit the clinic. Bring the letter, e.g. the discharge letter.", List.of(VISIT))))
                .isEmpty();
    }

    @Test
    void aClaimAboutATaskThatIsNotPublishedIsUnknown() {
        assertThat(refusals(new SummaryOutput.Statement("Change the dressing.",
                List.of(UUID.randomUUID().toString()), List.of())))
                .containsExactly("0:unknown_task");
        assertThat(refusals(new SummaryOutput.Statement("Change the dressing.",
                List.of(VISIT.taskId().toString().toUpperCase(java.util.Locale.ROOT)), List.of())))
                .containsExactly("0:unknown_task");
    }
}
