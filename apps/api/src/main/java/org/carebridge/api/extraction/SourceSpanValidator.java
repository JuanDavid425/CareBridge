package org.carebridge.api.extraction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.documents.ExtractedNote;

/**
 * Checks model output against the note it came from. A proposal is kept only when every field is
 * within the plan's limits, its kind is in {@link ExtractableTaskKinds}, and its span lies inside
 * the note and quotes the note exactly. Everything else is refused item by item with a stable code;
 * the refused values themselves are dropped, never stored or logged.
 */
public final class SourceSpanValidator {

    public static final int MAX_PROPOSALS = 50;
    public static final int MAX_TITLE = 120;
    public static final int MAX_INSTRUCTIONS = 1000;
    public static final int MAX_DUE_DAYS = 90;
    public static final int MAX_SPAN = 1000;

    public static final String MISSING_ITEM = "missing_item";
    public static final String UNSUPPORTED_KIND = "unsupported_kind";
    public static final String INVALID_AUDIENCE = "invalid_audience";
    public static final String INVALID_TITLE = "invalid_title";
    public static final String INVALID_INSTRUCTIONS = "invalid_instructions";
    public static final String INVALID_DUE = "invalid_due";
    public static final String INVALID_CONFIDENCE = "invalid_confidence";
    public static final String MISSING_SPAN = "missing_span";
    public static final String SPAN_OUT_OF_RANGE = "span_out_of_range";
    public static final String SPAN_TOO_LONG = "span_too_long";
    public static final String QUOTE_MISMATCH = "quote_mismatch";
    public static final String DUPLICATE = "duplicate";
    public static final String TOO_MANY = "too_many";

    private SourceSpanValidator() {
    }

    /** A proposal that passed every check; offsets are code points into the validated note. */
    public record ValidProposal(TaskKind kind, String title, String instructions, TaskAudience audience,
            Integer dueInDays, int spanStart, int spanEnd, Confidence confidence) {
    }

    /** @param index position in the model's list, so a refusal can be traced without its content */
    public record Rejection(int index, String code) {

        public String encoded() {
            return index + ":" + code;
        }
    }

    public record Result(List<ValidProposal> accepted, List<Rejection> rejected) {

        public Result {
            accepted = List.copyOf(accepted);
            rejected = List.copyOf(rejected);
        }
    }

    /**
     * @throws ExtractionProviderException {@code invalid_output} when there is no task list at all
     */
    public static Result validate(ExtractionOutput output, ExtractedNote note) {
        if (output == null || output.tasks() == null) {
            throw new ExtractionProviderException(ExtractionProviderException.INVALID_OUTPUT,
                    "The model answer has no task list");
        }
        List<ValidProposal> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<ExtractionOutput.ProposedTask> tasks = output.tasks();
        for (int i = 0; i < tasks.size(); i++) {
            Object checked = check(tasks.get(i), note);
            if (checked instanceof String code) {
                rejected.add(new Rejection(i, code));
                continue;
            }
            ValidProposal proposal = (ValidProposal) checked;
            if (!seen.add(proposal.kind().code() + ":" + proposal.spanStart() + ":" + proposal.spanEnd())) {
                rejected.add(new Rejection(i, DUPLICATE));
            } else if (accepted.size() >= MAX_PROPOSALS) {
                rejected.add(new Rejection(i, TOO_MANY));
            } else {
                accepted.add(proposal);
            }
        }
        return new Result(accepted, rejected);
    }

    /** The valid proposal, or the code of the first check it fails. */
    private static Object check(ExtractionOutput.ProposedTask task, ExtractedNote note) {
        if (task == null) {
            return MISSING_ITEM;
        }
        Optional<TaskKind> kind = ExtractableTaskKinds.parse(task.kind());
        if (kind.isEmpty()) {
            return UNSUPPORTED_KIND;
        }
        Optional<TaskAudience> audience = TaskAudience.parse(task.audience());
        if (audience.isEmpty()) {
            return INVALID_AUDIENCE;
        }
        String title = task.title() == null ? "" : task.title().strip().replaceAll("\\s+", " ");
        if (title.isEmpty() || CodePoints.length(title) > MAX_TITLE
                || title.codePoints().anyMatch(Character::isISOControl)) {
            return INVALID_TITLE;
        }
        String instructions = task.instructions() == null ? "" : task.instructions().strip();
        if (CodePoints.length(instructions) > MAX_INSTRUCTIONS
                || instructions.codePoints().anyMatch(c -> c != '\n' && Character.isISOControl(c))) {
            return INVALID_INSTRUCTIONS;
        }
        if (task.dueInDays() != null && (task.dueInDays() < 0 || task.dueInDays() > MAX_DUE_DAYS)) {
            return INVALID_DUE;
        }
        Optional<Confidence> confidence = Confidence.parse(task.confidence());
        if (confidence.isEmpty()) {
            return INVALID_CONFIDENCE;
        }
        ExtractionOutput.SourceSpan span = task.source();
        if (span == null || span.start() == null || span.end() == null || span.quote() == null) {
            return MISSING_SPAN;
        }
        int start = span.start();
        int end = span.end();
        if (start < 0 || end <= start || end > note.charCount()) {
            return SPAN_OUT_OF_RANGE;
        }
        if (end - start > MAX_SPAN) {
            return SPAN_TOO_LONG;
        }
        if (!CodePoints.slice(note.text(), start, end).equals(span.quote())) {
            return QUOTE_MISMATCH;
        }
        return new ValidProposal(kind.get(), title, instructions, audience.get(), task.dueInDays(), start, end,
                confidence.get());
    }
}
