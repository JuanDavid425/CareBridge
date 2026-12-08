package org.carebridge.api.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.documents.NoteTextExtractor;
import org.junit.jupiter.api.Test;

class MockExtractionProviderTest {

    static final String NOTE_TEXT = """
            # Discharge summary (DEMO)
            SYNTHETIC: Señora Ruiz went home on day 4.
            - Book a follow-up appointment at the heart clinic within 10 days.
            - Pharmacist to review the new tablets.
            - Arrange a walking frame before the first night at home.
            * Daughter to learn how to change the dressing.
            2. Teach the patient to weigh herself every morning.
            The ward was quiet.
            - Explain the medication leaflet.
            """;

    static ExtractedNote note(String text) {
        return NoteTextExtractor.read("text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }

    static ExtractionOutput run(ExtractedNote note) {
        ExtractionPrompt prompt = ExtractionPrompt.current();
        return new MockExtractionProvider().extract(new ExtractionProvider.Request(prompt.version(),
                prompt.render(note.text()), note, ExtractableTaskKinds.codes()));
    }

    @Test
    void proposesOneTaskPerMatchingLineWithSpansThatPassValidation() {
        ExtractedNote note = note(NOTE_TEXT);
        ExtractionOutput output = run(note);

        assertThat(output.tasks()).extracting(ExtractionOutput.ProposedTask::kind).containsExactly(
                "follow_up_appointment", "medication_review", "equipment", "home_care", "education",
                "medication_review");
        assertThat(output.tasks()).extracting(ExtractionOutput.ProposedTask::audience).containsExactly(
                "patient", "care_team", "patient", "caregiver", "patient", "care_team");
        assertThat(output.tasks()).extracting(ExtractionOutput.ProposedTask::dueInDays)
                .containsExactly(10, null, null, null, null, null);
        assertThat(output.tasks()).extracting(ExtractionOutput.ProposedTask::confidence).containsExactly(
                "high", "medium", "medium", "medium", "medium", "low");
        // List markers are outside the span; the quote starts at the words.
        assertThat(output.tasks().get(0).source().quote())
                .isEqualTo("Book a follow-up appointment at the heart clinic within 10 days.");
        assertThat(output.tasks().get(4).title()).isEqualTo("Teach the patient to weigh herself every morning.");

        SourceSpanValidator.Result result = SourceSpanValidator.validate(output, note);
        assertThat(result.rejected()).isEmpty();
        assertThat(result.accepted()).hasSize(6);
    }

    @Test
    void isDeterministic() {
        ExtractedNote note = note(NOTE_TEXT);
        assertThat(run(note)).isEqualTo(run(note));
    }

    @Test
    void readsDueTimesInDaysAndWeeks() {
        assertThat(MockExtractionProvider.dueInDays("see the gp within 3 days")).isEqualTo(3);
        assertThat(MockExtractionProvider.dueInDays("clinic in 2 weeks")).isEqualTo(14);
        assertThat(MockExtractionProvider.dueInDays("review within a week")).isEqualTo(7);
        assertThat(MockExtractionProvider.dueInDays("call tomorrow")).isEqualTo(1);
        assertThat(MockExtractionProvider.dueInDays("clinic in 120 days")).isNull();
        assertThat(MockExtractionProvider.dueInDays("clinic in 20 weeks")).isNull();
        assertThat(MockExtractionProvider.dueInDays("no time given")).isNull();
    }

    @Test
    void cutsLongLinesToATitleAtAWordBoundary() {
        String line = "Book a follow-up appointment " + "with the community heart failure team ".repeat(5);
        String title = MockExtractionProvider.title(line);
        assertThat(CodePoints.length(title)).isLessThanOrEqualTo(MockExtractionProvider.MAX_TITLE);
        assertThat(title).endsWith("…").doesNotContain("  ");
    }

    @Test
    void ignoresHeadingsAndKindsOutsideTheAllowedList() {
        ExtractedNote note = note("# Medication (DEMO)\nSYNTHETIC: review the medication.\n");
        ExtractionPrompt prompt = ExtractionPrompt.current();
        ExtractionOutput output = new MockExtractionProvider().extract(new ExtractionProvider.Request(
                prompt.version(), prompt.render(note.text()), note, List.of("education")));
        assertThat(output.tasks()).isEmpty();
    }
}
