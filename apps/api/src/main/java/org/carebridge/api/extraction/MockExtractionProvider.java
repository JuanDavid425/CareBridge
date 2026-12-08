package org.carebridge.api.extraction;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.carebridge.api.documents.ExtractedNote;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Deterministic stand-in for a model: keyword rules over each line of the note. It needs no
 * network or credentials, gives the same answer for the same note every time, and goes through the
 * same validation as a real model, so demos and tests exercise the whole path.
 *
 * <p>A line that names exactly one task kind becomes a proposal; its source span is the line
 * without a list marker or the {@code SYNTHETIC:} prefix. Confidence is {@code high} when the line
 * also gives a time, {@code medium} without one and {@code low} when several kinds match.
 */
@Component
@ConditionalOnProperty(name = "carebridge.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockExtractionProvider implements ExtractionProvider {

    public static final String NAME = "mock";
    public static final String MODEL = "carebridge-keyword-rules-1";

    static final int MAX_TITLE = 120;

    /** Checked in this order; the first match decides the kind. */
    private static final Map<String, List<String>> KEYWORDS = orderedKeywords();

    private static final Pattern PREFIX = Pattern.compile("^(?:[-*+]\\s+|\\d{1,3}[.)]\\s+)?(?:SYNTHETIC:\\s*)?");
    private static final Pattern DAYS = Pattern.compile("\\b(?:within|in|after)\\s+(\\d{1,3})\\s+days?\\b");
    private static final Pattern WEEKS = Pattern.compile("\\b(?:within|in|after)\\s+(\\d{1,2})\\s+weeks?\\b");
    private static final Pattern ONE_WEEK = Pattern.compile("\\b(?:within|in|after)\\s+(?:a|one)\\s+week\\b");
    private static final Pattern CAREGIVER = Pattern.compile("\\b(?:caregiver|carer|daughter|son|partner|family)\\b");
    private static final Pattern CARE_TEAM = Pattern.compile("\\b(?:nurse|pharmacist|care team|ward|gp)\\b");

    private static Map<String, List<String>> orderedKeywords() {
        Map<String, List<String>> map = new java.util.LinkedHashMap<>();
        map.put("follow_up_appointment", List.of("follow-up", "follow up", "appointment", "clinic visit", "outpatient"));
        map.put("medication_review", List.of("medication", "medicine", "dose", "tablet", "prescription"));
        map.put("equipment", List.of("walking frame", "walker", "wheelchair", "commode", "grab rail", "oxygen",
                "equipment"));
        map.put("home_care", List.of("home visit", "district nurse", "wound", "dressing", "home care"));
        map.put("education", List.of("teach", "explain", "education", "leaflet", "show how"));
        return map;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public ExtractionOutput extract(Request request) {
        ExtractedNote note = request.note();
        Set<String> allowed = Set.copyOf(request.allowedKinds());
        List<ExtractionOutput.ProposedTask> tasks = new ArrayList<>();
        for (ExtractedNote.LineSpan line : note.lines()) {
            String raw = CodePoints.slice(note.text(), line.start(), line.end());
            if (raw.isBlank() || raw.stripLeading().startsWith("#")) {
                continue;
            }
            Matcher prefix = PREFIX.matcher(raw);
            int lead = prefix.lookingAt() ? CodePoints.length(raw.substring(0, prefix.end())) : 0;
            String content = CodePoints.slice(raw, lead, CodePoints.length(raw)).stripTrailing();
            if (content.isBlank()) {
                continue;
            }
            String lower = content.toLowerCase(Locale.ROOT);
            Set<String> kinds = new LinkedHashSet<>();
            KEYWORDS.forEach((kind, words) -> {
                if (allowed.contains(kind) && words.stream().anyMatch(lower::contains)) {
                    kinds.add(kind);
                }
            });
            if (kinds.isEmpty()) {
                continue;
            }
            String kind = kinds.iterator().next();
            Integer due = dueInDays(lower);
            String confidence = kinds.size() > 1 ? "low" : due != null ? "high" : "medium";
            int start = line.start() + lead;
            int end = start + CodePoints.length(content);
            tasks.add(new ExtractionOutput.ProposedTask(kind, title(content), "", audience(kind, lower), due,
                    new ExtractionOutput.SourceSpan(start, end, content), confidence));
        }
        return new ExtractionOutput(tasks);
    }

    static Integer dueInDays(String lower) {
        Matcher days = DAYS.matcher(lower);
        if (days.find()) {
            int n = Integer.parseInt(days.group(1));
            return n <= 90 ? n : null;
        }
        Matcher weeks = WEEKS.matcher(lower);
        if (weeks.find()) {
            int n = Integer.parseInt(weeks.group(1)) * 7;
            return n <= 90 ? n : null;
        }
        if (ONE_WEEK.matcher(lower).find()) {
            return 7;
        }
        if (lower.contains("tomorrow")) {
            return 1;
        }
        return null;
    }

    private static String audience(String kind, String lower) {
        if (CAREGIVER.matcher(lower).find()) {
            return "caregiver";
        }
        if (kind.equals("medication_review") || kind.equals("home_care") || CARE_TEAM.matcher(lower).find()) {
            return "care_team";
        }
        return "patient";
    }

    /** The line itself, whitespace collapsed, cut at a word boundary to fit the title limit. */
    static String title(String content) {
        String collapsed = content.strip().replaceAll("\\s+", " ");
        if (CodePoints.length(collapsed) <= MAX_TITLE) {
            return collapsed;
        }
        String cut = CodePoints.slice(collapsed, 0, MAX_TITLE - 1);
        int space = cut.lastIndexOf(' ');
        if (space > MAX_TITLE / 2) {
            cut = cut.substring(0, space);
        }
        return cut.stripTrailing() + "…";
    }
}
