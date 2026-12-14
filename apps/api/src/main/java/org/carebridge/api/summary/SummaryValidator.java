package org.carebridge.api.summary;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.documents.ContentHashes;

/**
 * Checks a model's summary against the publication it explains and the snippets it was given.
 * A summary is all or nothing: one refused statement refuses the whole answer, because a partial
 * explanation of a care plan could leave out the step that matters.
 *
 * <p>Refusal codes, as {@code <index>:<code>} per statement or {@code output:}/{@code plan:}:
 * <ul>
 *   <li>{@code output:no_statements}, {@code output:too_many_statements}</li>
 *   <li>{@code text_missing}, {@code text_too_long}, {@code control_characters} (control, invisible
 *       format and line/paragraph separator characters),
 *       {@code link_not_allowed} (URLs, {@code www.}, e-mail addresses, bare domain names)</li>
 *   <li>{@code no_task_citation}, {@code unknown_task}, {@code unknown_resource},
 *       {@code duplicate_citation}</li>
 *   <li>{@code resource_not_for_task}: a snippet cited beside tasks it was not retrieved for</li>
 *   <li>{@code date_not_in_cited_task}: a {@code YYYY-MM-DD} that is not a cited task's due date</li>
 *   <li>{@code number_not_in_evidence}: any other number not written in a cited task or snippet</li>
 *   <li>{@code plan:task_not_covered}: a published task no statement cites</li>
 * </ul>
 *
 * <p>Links, dates and numbers are checked on the NFKC form of the text, so full-width or
 * compatibility characters ({@code ３}, {@code ｗｗｗ．}) count like their plain forms, and digits of
 * any script count as numbers. Numbers written as words ("three") are not recognised; the reviewer
 * reads every statement before a summary is accepted.
 */
public final class SummaryValidator {

    public static final int MAX_STATEMENTS = 30;
    public static final int MAX_CHARS = 500;

    private static final Pattern DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)?", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LINK = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]*://|\\bwww\\.|[\\w.+-]+@[\\w-]+\\.[\\w.]+|\\bmailto:"
                    + "|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|org|net|info|io|co|app|dev|health|care|clinic"
                    + "|gov|edu|uk|us|es|de|fr|invalid|example|test)\\b)");

    private SummaryValidator() {
    }

    /** Either the statements to store or the refusal codes, never both. */
    public record Result(List<SummaryStatement> statements, List<String> refusals) {

        public Result {
            statements = List.copyOf(statements);
            refusals = List.copyOf(refusals);
        }

        public boolean valid() {
            return refusals.isEmpty();
        }
    }

    public static Result validate(SummaryOutput output, List<PublishedTask> tasks,
            List<SnippetRetriever.Retrieved> retrieved) {
        List<String> refusals = new ArrayList<>();
        if (output == null || output.statements() == null || output.statements().isEmpty()) {
            return new Result(List.of(), List.of("output:no_statements"));
        }
        if (output.statements().size() > MAX_STATEMENTS) {
            return new Result(List.of(), List.of("output:too_many_statements"));
        }
        Map<String, PublishedTask> byId = tasks.stream()
                .collect(Collectors.toMap(t -> t.taskId().toString(), Function.identity()));
        Map<String, SnippetRetriever.Retrieved> snippets = retrieved.stream()
                .collect(Collectors.toMap(r -> r.snippet().ref(), Function.identity()));
        Set<String> covered = new HashSet<>();
        List<SummaryStatement> statements = new ArrayList<>();
        int index = 0;
        for (SummaryOutput.Statement s : output.statements()) {
            Set<String> codes = new LinkedHashSet<>();
            String text = s == null || s.text() == null ? "" : s.text().strip();
            List<String> taskIds = s == null || s.taskIds() == null ? List.of() : s.taskIds();
            List<String> resourceIds = s == null || s.resourceIds() == null ? List.of() : s.resourceIds();
            if (text.isEmpty()) {
                codes.add("text_missing");
            } else if (text.length() > MAX_CHARS) {
                codes.add("text_too_long");
            }
            if (text.codePoints().anyMatch(SummaryValidator::hiddenOrBreaking)) {
                codes.add("control_characters");
            }
            String plain = Normalizer.normalize(text, Normalizer.Form.NFKC);
            if (LINK.matcher(plain).find()) {
                codes.add("link_not_allowed");
            }
            if (taskIds.isEmpty()) {
                codes.add("no_task_citation");
            }
            if (new HashSet<>(taskIds).size() != taskIds.size()
                    || new HashSet<>(resourceIds).size() != resourceIds.size()) {
                codes.add("duplicate_citation");
            }
            List<PublishedTask> cited = new ArrayList<>();
            for (String id : taskIds) {
                PublishedTask task = id == null ? null : byId.get(id);
                if (task == null) {
                    codes.add("unknown_task");
                } else {
                    cited.add(task);
                }
            }
            List<EducationSnippet> usedSnippets = new ArrayList<>();
            for (String ref : resourceIds) {
                SnippetRetriever.Retrieved snippet = ref == null ? null : snippets.get(ref);
                if (snippet == null) {
                    codes.add("unknown_resource");
                    continue;
                }
                usedSnippets.add(snippet.snippet());
                if (cited.stream().noneMatch(t -> snippet.taskIds().contains(t.taskId()))) {
                    codes.add("resource_not_for_task");
                }
            }
            if (!codes.contains("unknown_task")) {
                checkNumbers(plain, cited, usedSnippets, codes);
            }
            if (codes.isEmpty()) {
                covered.addAll(taskIds);
                statements.add(new SummaryStatement(text, taskIds.stream().map(UUID::fromString).toList(),
                        resourceIds));
            } else {
                final int at = index;
                codes.forEach(code -> refusals.add(at + ":" + code));
            }
            index++;
        }
        if (tasks.stream().anyMatch(t -> !covered.contains(t.taskId().toString())) && refusals.isEmpty()) {
            refusals.add("plan:task_not_covered");
        }
        return refusals.isEmpty() ? new Result(statements, List.of()) : new Result(List.of(), refusals);
    }

    private static boolean hiddenOrBreaking(int c) {
        int type = Character.getType(c);
        return Character.isISOControl(c) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    private static void checkNumbers(String text, List<PublishedTask> cited, List<EducationSnippet> snippets,
            Set<String> codes) {
        Set<String> dueDates = cited.stream().map(t -> t.dueDate().toString()).collect(Collectors.toSet());
        Matcher dates = DATE.matcher(text);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (dates.find()) {
            if (!dueDates.contains(dates.group())) {
                codes.add("date_not_in_cited_task");
            }
            rest.append(text, last, dates.start()).append(' ');
            last = dates.end();
        }
        rest.append(text.substring(last));
        StringBuilder evidence = new StringBuilder();
        cited.forEach(t -> evidence.append(t.title()).append('\n').append(t.instructions()).append('\n'));
        snippets.forEach(s -> evidence.append(s.title()).append('\n').append(s.text()).append('\n'));
        Set<String> allowed = new HashSet<>();
        Matcher inEvidence = NUMBER.matcher(Normalizer.normalize(evidence, Normalizer.Form.NFKC));
        while (inEvidence.find()) {
            allowed.add(inEvidence.group());
        }
        Matcher numbers = NUMBER.matcher(rest);
        while (numbers.find()) {
            if (!allowed.contains(numbers.group())) {
                codes.add("number_not_in_evidence");
            }
        }
    }

    /** SHA-256 over the statements in order: citations, then the text, one line each. */
    public static String contentSha256(List<SummaryStatement> statements) {
        StringBuilder canonical = new StringBuilder("carebridge.summary.v1\n");
        for (SummaryStatement s : statements) {
            canonical.append(s.taskIds().stream().map(UUID::toString).collect(Collectors.joining(",")))
                    .append('|').append(String.join(",", s.resourceIds()))
                    .append('|').append(s.text()).append('\n');
        }
        return ContentHashes.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }
}
