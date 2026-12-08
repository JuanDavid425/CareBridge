package org.carebridge.api.extraction;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.carebridge.api.documents.ContentHashes;

/**
 * The versioned extraction prompt. The template is a classpath file named after its version, and
 * every job records {@link #VERSION} and {@link #sha256()}, so a proposal can always be traced to
 * the exact instructions the model was given. Changing the wording means a new version file.
 */
public final class ExtractionPrompt {

    public static final String VERSION = "extract-tasks.v1";

    private static final String RESOURCE = "/prompts/" + VERSION + ".txt";
    private static final ExtractionPrompt CURRENT = load();

    private final String template;
    private final String sha256;

    private ExtractionPrompt(String template) {
        this.template = template;
        this.sha256 = ContentHashes.sha256(template);
    }

    public static ExtractionPrompt current() {
        return CURRENT;
    }

    private static ExtractionPrompt load() {
        try (InputStream in = ExtractionPrompt.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing prompt template " + RESOURCE);
            }
            return new ExtractionPrompt(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String version() {
        return VERSION;
    }

    /** SHA-256 of the template as stored, before any note is filled in. */
    public String sha256() {
        return sha256;
    }

    public String template() {
        return template;
    }

    /**
     * The prompt for one note. The note goes in last, in one pass, so text inside it that looks
     * like a placeholder is never replaced.
     */
    public String render(String noteText) {
        String head = template
                .replace("{allowed_kinds}", String.join(", ", ExtractableTaskKinds.codes()))
                .replace("{char_count}", Integer.toString(noteText.codePointCount(0, noteText.length())));
        int at = head.indexOf("{note}");
        if (at < 0) {
            throw new IllegalStateException("Prompt " + VERSION + " has no {note} placeholder");
        }
        return head.substring(0, at) + noteText + head.substring(at + "{note}".length());
    }
}
