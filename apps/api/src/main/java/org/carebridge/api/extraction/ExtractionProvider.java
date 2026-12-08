package org.carebridge.api.extraction;

import java.util.List;
import org.carebridge.api.documents.ExtractedNote;

/**
 * A model that turns one note into {@link ExtractionOutput}. Chosen by {@code carebridge.ai-provider};
 * {@code mock} is deterministic and needs no credentials. Implementations return whatever the model
 * said (it is validated afterwards) and throw {@link ExtractionProviderException} when the model
 * cannot be reached or answers with something that is not the requested JSON.
 */
public interface ExtractionProvider {

    /** Stored on every job, e.g. {@code mock}. Lower-case letters, digits and dashes. */
    String name();

    /** Model identifier as the provider reports it. */
    String model();

    ExtractionOutput extract(Request request);

    /**
     * @param promptVersion {@link ExtractionPrompt#VERSION}
     * @param prompt        the rendered prompt, note included
     * @param note          the note the offsets refer to
     * @param allowedKinds  task kind codes the answer may use
     */
    record Request(String promptVersion, String prompt, ExtractedNote note, List<String> allowedKinds) {
    }
}
