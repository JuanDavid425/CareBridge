package org.carebridge.api.summary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.carebridge.api.careplan.PublishedTask;
import org.springframework.stereotype.Component;

/**
 * Picks reviewed snippets for the tasks of one publication (retrieval {@value #VERSION}).
 *
 * <p>The query is the publication snapshot of a case the caller was allowed to read, never live
 * tasks, notes or proposals, so nothing from another case or an unapproved draft can steer it.
 * Candidates are {@link EducationLibrary#approved() approved} snippets of the task's kind only. A
 * snippet is relevant when it shares at least one keyword with the task's title or instructions;
 * otherwise the kind's {@code general} snippet is used. Each task gets at most one snippet,
 * {@code other} tasks get none, and at most {@value #MAX_SNIPPETS} distinct snippets are returned,
 * in the order of the tasks that asked for them.
 */
@Component
public class SnippetRetriever {

    public static final String VERSION = "keyword-kind-v1";
    public static final int MAX_SNIPPETS = 4;

    private final EducationLibrary library;

    public SnippetRetriever(EducationLibrary library) {
        this.library = library;
    }

    /** A snippet and the published tasks it was retrieved for, with why. */
    public record Retrieved(EducationSnippet snippet, List<java.util.UUID> taskIds, String reason) {

        public Retrieved {
            taskIds = List.copyOf(taskIds);
        }
    }

    public List<Retrieved> retrieve(List<PublishedTask> tasks) {
        Map<String, Retrieved> picked = new LinkedHashMap<>();
        List<PublishedTask> ordered = tasks.stream()
                .sorted(Comparator.comparing(PublishedTask::dueDate).thenComparing(PublishedTask::taskId))
                .toList();
        for (PublishedTask task : ordered) {
            Match match = best(task);
            if (match == null) {
                continue;
            }
            Retrieved existing = picked.get(match.snippet().ref());
            if (existing != null) {
                List<java.util.UUID> ids = new ArrayList<>(existing.taskIds());
                ids.add(task.taskId());
                picked.put(match.snippet().ref(), new Retrieved(existing.snippet(), ids, existing.reason()));
            } else if (picked.size() < MAX_SNIPPETS) {
                picked.put(match.snippet().ref(), new Retrieved(match.snippet(), List.of(task.taskId()), match.reason()));
            }
        }
        return List.copyOf(picked.values());
    }

    private record Match(EducationSnippet snippet, String reason) {
    }

    private Match best(PublishedTask task) {
        Set<String> words = words(task.title() + " " + task.instructions());
        EducationSnippet bestSnippet = null;
        int bestScore = 0;
        EducationSnippet general = null;
        for (EducationSnippet s : library.approved()) {
            if (!s.taskKinds().contains(task.kind())) {
                continue;
            }
            int score = (int) s.keywords().stream().filter(words::contains).count();
            if (score > bestScore) {
                bestScore = score;
                bestSnippet = s;
            }
            if (s.general() && general == null) {
                general = s;
            }
        }
        if (bestSnippet != null) {
            return new Match(bestSnippet, "keywords:" + bestScore);
        }
        return general == null ? null : new Match(general, "kind_general");
    }

    /** Lower-case words; hyphenated words count whole and by their parts. */
    static Set<String> words(String text) {
        Set<String> out = new TreeSet<>();
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}-]+")) {
            String w = raw.replaceAll("^-+|-+$", "");
            if (w.isEmpty()) {
                continue;
            }
            out.add(w);
            if (w.contains("-")) {
                for (String part : w.split("-")) {
                    if (!part.isEmpty()) {
                        out.add(part);
                    }
                }
            }
        }
        return out;
    }
}
