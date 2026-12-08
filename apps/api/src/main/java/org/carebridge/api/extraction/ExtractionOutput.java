package org.carebridge.api.extraction;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/**
 * The structured output a model must return for prompt {@link ExtractionPrompt#VERSION}.
 *
 * <p>Shaped for structured-output converters: plain records, the descriptions below become the JSON
 * schema the provider sends with the prompt. Everything in here is untrusted until
 * {@link SourceSpanValidator} has checked it against the note; codes are strings on purpose so an
 * unknown kind arrives as a refusable value instead of a parse failure for the whole answer.
 */
@JsonClassDescription("Follow-up tasks a synthetic discharge note asks for, each with its source span")
public record ExtractionOutput(
        @JsonPropertyDescription("Tasks in the order they appear in the note; empty when the note asks for none")
        List<ProposedTask> tasks) {

    @JsonClassDescription("One task the note asks for")
    public record ProposedTask(
            @JsonPropertyDescription("One of the allowed task kinds listed in the prompt")
            String kind,
            @JsonPropertyDescription("Short imperative title, at most 120 characters")
            String title,
            @JsonPropertyDescription("What to do, in plain words, at most 1000 characters; may be empty")
            String instructions,
            @JsonPropertyDescription("Who carries it out: patient, caregiver or care_team")
            String audience,
            @JsonPropertyDescription("Days after discharge it is due, 0 to 90; null when the note gives no time")
            Integer dueInDays,
            @JsonPropertyDescription("Where the note asks for it")
            SourceSpan source,
            @JsonPropertyDescription("How sure you are that the note asks for this task: low, medium or high")
            String confidence) {
    }

    @JsonClassDescription("A span of the note text in Unicode code points, end exclusive, with the exact text")
    public record SourceSpan(
            @JsonPropertyDescription("Offset of the first code point") Integer start,
            @JsonPropertyDescription("Offset after the last code point") Integer end,
            @JsonPropertyDescription("The note text between start and end, copied exactly") String quote) {
    }
}
