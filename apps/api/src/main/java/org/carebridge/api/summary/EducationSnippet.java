package org.carebridge.api.summary;

import java.util.List;
import org.carebridge.api.documents.ContentHashes;

/**
 * One reviewed educational snippet from the demo library. Only {@code approved} snippets are ever
 * retrieved; retired ones stay in the file so old summaries can still be traced to their text.
 *
 * @param id        stable id such as {@code EDU-MED-LIST}; a wording change is a new {@code version}
 * @param taskKinds task kind codes the snippet explains
 * @param keywords  lower-case words that make it relevant to a task's title or instructions
 * @param general   used for its kinds when no keyword matches
 */
public record EducationSnippet(
        String id,
        int version,
        String status,
        String title,
        List<String> taskKinds,
        List<String> keywords,
        boolean general,
        String text,
        String reviewedBy,
        String reviewedOn) {

    public static final String APPROVED = "approved";

    public EducationSnippet {
        taskKinds = List.copyOf(taskKinds);
        keywords = List.copyOf(keywords);
    }

    public boolean isApproved() {
        return APPROVED.equals(status);
    }

    /** {@code EDU-MED-LIST@2}: how statements and stored references name the snippet. */
    public String ref() {
        return id + "@" + version;
    }

    /** SHA-256 of the title and text as given to the model. */
    public String sha256() {
        return ContentHashes.sha256(title + "\n" + text);
    }
}
