package org.carebridge.api.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.documents.NoteTextExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SourceSpanValidatorTest {

    /** "Tomás" puts a non-ASCII letter before the spans; the emoji is two UTF-16 units but one code point. */
    static final String TEXT = "SYNTHETIC note for Tomás 🙂\nBook a follow-up appointment within 7 days.\n";

    static final ExtractedNote NOTE = NoteTextExtractor.read("text/plain", TEXT.getBytes(StandardCharsets.UTF_8));

    /** Code points: line 1 is 26 long, so line 2 starts at 27. */
    static final int START = 27;
    static final String QUOTE = "Book a follow-up appointment within 7 days.";
    static final int END = START + QUOTE.length();

    static ExtractionOutput.ProposedTask task(String kind, String audience, Integer start, Integer end, String quote) {
        return new ExtractionOutput.ProposedTask(kind, "Book follow-up appointment", "", audience, 7,
                new ExtractionOutput.SourceSpan(start, end, quote), "high");
    }

    static ExtractionOutput.ProposedTask valid() {
        return task("follow_up_appointment", "patient", START, END, QUOTE);
    }

    static SourceSpanValidator.Result validate(ExtractionOutput.ProposedTask... tasks) {
        List<ExtractionOutput.ProposedTask> list = new ArrayList<>();
        Collections.addAll(list, tasks);
        return SourceSpanValidator.validate(new ExtractionOutput(list), NOTE);
    }

    @Test
    void acceptsATaskWhoseQuoteMatchesTheCodePointSpan() {
        SourceSpanValidator.Result result = validate(valid());

        assertThat(result.rejected()).isEmpty();
        assertThat(result.accepted()).singleElement().satisfies(p -> {
            assertThat(p.kind()).isEqualTo(TaskKind.FOLLOW_UP_APPOINTMENT);
            assertThat(p.audience()).isEqualTo(TaskAudience.PATIENT);
            assertThat(p.spanStart()).isEqualTo(START);
            assertThat(p.spanEnd()).isEqualTo(END);
            assertThat(p.confidence()).isEqualTo(Confidence.HIGH);
            assertThat(p.dueInDays()).isEqualTo(7);
        });
    }

    @Test
    void utf16OffsetsDoNotQuoteTheNote() {
        // A model counting UTF-16 units lands one past the emoji.
        SourceSpanValidator.Result result = validate(task("follow_up_appointment", "patient", START + 1, END + 1, QUOTE));
        assertThat(result.accepted()).isEmpty();
        assertThat(result.rejected()).extracting(SourceSpanValidator.Rejection::encoded)
                .containsExactly("0:" + SourceSpanValidator.QUOTE_MISMATCH);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(nullValues = "NULL", value = {
            "other is never proposed,     other,                 patient,   27, 70, unsupported_kind",
            "unknown kind,                surgery,               patient,   27, 70, unsupported_kind",
            "missing kind,                NULL,                  patient,   27, 70, unsupported_kind",
            "unknown audience,            follow_up_appointment, neighbour, 27, 70, invalid_audience",
            "negative start,              follow_up_appointment, patient,   -1, 70, span_out_of_range",
            "empty span,                  follow_up_appointment, patient,   27, 27, span_out_of_range",
            "reversed span,               follow_up_appointment, patient,   70, 27, span_out_of_range",
            "end past the text,           follow_up_appointment, patient,   27, 999, span_out_of_range",
            "missing start,               follow_up_appointment, patient,   NULL, 70, missing_span",
            "quote of another span,       follow_up_appointment, patient,   0, 43, quote_mismatch",
    })
    void refusesItemsByCode(String name, String kind, String audience, Integer start, Integer end, String code) {
        SourceSpanValidator.Result result = validate(task(kind, audience, start, end, QUOTE));
        assertThat(result.accepted()).isEmpty();
        assertThat(result.rejected()).extracting(SourceSpanValidator.Rejection::code).containsExactly(code);
    }

    @Test
    void refusesBadFieldsWithTheirOwnCodes() {
        ExtractionOutput.SourceSpan span = new ExtractionOutput.SourceSpan(START, END, QUOTE);
        SourceSpanValidator.Result result = validate(
                new ExtractionOutput.ProposedTask("education", "  ", "", "patient", null, span, "high"),
                new ExtractionOutput.ProposedTask("education", "x".repeat(121), "", "patient", null, span, "high"),
                new ExtractionOutput.ProposedTask("education", "Bell\u0007", "", "patient", null, span, "high"),
                new ExtractionOutput.ProposedTask("education", "Ok", "y".repeat(1001), "patient", null, span, "high"),
                new ExtractionOutput.ProposedTask("education", "Ok", "", "patient", 91, span, "high"),
                new ExtractionOutput.ProposedTask("education", "Ok", "", "patient", -1, span, "high"),
                new ExtractionOutput.ProposedTask("education", "Ok", "", "patient", null, span, "certain"),
                new ExtractionOutput.ProposedTask("education", "Ok", "", "patient", null, null, "low"),
                null);
        assertThat(result.accepted()).isEmpty();
        assertThat(result.rejected()).extracting(SourceSpanValidator.Rejection::encoded).containsExactly(
                "0:invalid_title", "1:invalid_title", "2:invalid_title", "3:invalid_instructions", "4:invalid_due",
                "5:invalid_due", "6:invalid_confidence", "7:missing_span", "8:missing_item");
    }

    @Test
    void normalizesTitleWhitespaceAndKeepsInstructionLineBreaks() {
        SourceSpanValidator.Result result = validate(new ExtractionOutput.ProposedTask("education", "  Teach\t the  plan ",
                " Step one.\nStep two. ", "caregiver", 0, new ExtractionOutput.SourceSpan(START, END, QUOTE), "low"));
        assertThat(result.accepted()).singleElement().satisfies(p -> {
            assertThat(p.title()).isEqualTo("Teach the plan");
            assertThat(p.instructions()).isEqualTo("Step one.\nStep two.");
            assertThat(p.dueInDays()).isZero();
        });
    }

    @Test
    void dropsDuplicatesAndCapsTheNumberOfProposals() {
        List<ExtractionOutput.ProposedTask> tasks = new ArrayList<>();
        tasks.add(valid());
        tasks.add(valid());
        for (int i = 0; i < SourceSpanValidator.MAX_PROPOSALS + 2; i++) {
            int start = START + (i % QUOTE.length());
            tasks.add(new ExtractionOutput.ProposedTask(i % 2 == 0 ? "education" : "equipment", "Task " + i, "",
                    "patient", null, new ExtractionOutput.SourceSpan(start, start + 1,
                    CodePoints.slice(TEXT, start, start + 1)), "medium"));
        }
        SourceSpanValidator.Result result = SourceSpanValidator.validate(new ExtractionOutput(tasks), NOTE);

        assertThat(result.accepted()).hasSize(SourceSpanValidator.MAX_PROPOSALS);
        assertThat(result.rejected()).extracting(SourceSpanValidator.Rejection::code)
                .startsWith(SourceSpanValidator.DUPLICATE)
                .contains(SourceSpanValidator.TOO_MANY);
        assertThat(result.rejected().get(0).index()).isEqualTo(1);
    }

    @Test
    void anAnswerWithoutATaskListIsInvalidOutput() {
        assertThatThrownBy(() -> SourceSpanValidator.validate(new ExtractionOutput(null), NOTE))
                .isInstanceOfSatisfying(ExtractionProviderException.class,
                        e -> assertThat(e.code()).isEqualTo(ExtractionProviderException.INVALID_OUTPUT));
        assertThatThrownBy(() -> SourceSpanValidator.validate(null, NOTE))
                .isInstanceOf(ExtractionProviderException.class);
    }

    @Test
    void anEmptyTaskListIsAValidAnswer() {
        SourceSpanValidator.Result result = validate();
        assertThat(result.accepted()).isEmpty();
        assertThat(result.rejected()).isEmpty();
    }
}
