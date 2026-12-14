package org.carebridge.api.summary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.documents.ContentHashes;

/**
 * The versioned summary prompt ({@value #VERSION}). Every summary records the version and the
 * template's SHA-256. Tasks and snippets go in as one JSON object per line with {@code <} and
 * {@code >} escaped, so their text cannot close the data blocks or be read as instructions.
 */
public final class SummaryPrompt {

    public static final String VERSION = "plan-summary.v1";

    private static final String RESOURCE = "/prompts/" + VERSION + ".txt";
    private static final SummaryPrompt CURRENT = load();
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String template;
    private final String sha256;

    private SummaryPrompt(String template) {
        this.template = template;
        this.sha256 = ContentHashes.sha256(template);
    }

    public static SummaryPrompt current() {
        return CURRENT;
    }

    private static SummaryPrompt load() {
        try (InputStream in = SummaryPrompt.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing prompt template " + RESOURCE);
            }
            return new SummaryPrompt(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String version() {
        return VERSION;
    }

    public String sha256() {
        return sha256;
    }

    public String render(List<PublishedTask> tasks, List<SnippetRetriever.Retrieved> retrieved) {
        StringBuilder taskLines = new StringBuilder();
        for (PublishedTask t : tasks) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", t.taskId().toString());
            line.put("kind", t.kind());
            line.put("audience", t.audience());
            line.put("dueDate", t.dueDate().toString());
            line.put("title", t.title());
            line.put("instructions", t.instructions());
            taskLines.append(json(line)).append('\n');
        }
        StringBuilder snippetLines = new StringBuilder();
        for (SnippetRetriever.Retrieved r : retrieved) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", r.snippet().ref());
            line.put("forTasks", r.taskIds().stream().map(Object::toString).toList());
            line.put("title", r.snippet().title());
            line.put("text", r.snippet().text());
            snippetLines.append(json(line)).append('\n');
        }
        // Data goes in last, in one pass each, so placeholder-like text inside it is never replaced.
        String head = template
                .replace("{max_statements}", Integer.toString(SummaryValidator.MAX_STATEMENTS))
                .replace("{max_chars}", Integer.toString(SummaryValidator.MAX_CHARS));
        int tasksAt = head.indexOf("{tasks}");
        int snippetsAt = head.indexOf("{snippets}");
        if (tasksAt < 0 || snippetsAt < tasksAt) {
            throw new IllegalStateException("Prompt " + VERSION + " needs {tasks} before {snippets}");
        }
        return head.substring(0, tasksAt) + taskLines.toString().strip()
                + head.substring(tasksAt + "{tasks}".length(), snippetsAt) + snippetLines.toString().strip()
                + head.substring(snippetsAt + "{snippets}".length());
    }

    private static String json(Map<String, Object> line) {
        try {
            return JSON.writeValueAsString(line).replace("<", "\\u003c").replace(">", "\\u003e");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("prompt line could not be written", e);
        }
    }
}
