package org.carebridge.api.summary;

import java.util.List;
import org.carebridge.api.careplan.PublishedTask;

/**
 * A model that explains a published plan in plain language. Chosen by {@code carebridge.ai-provider};
 * {@code mock} is deterministic and needs no credentials. Implementations return what the model
 * said (validated afterwards) and throw {@link SummaryProviderException} when it cannot be reached.
 */
public interface SummaryProvider {

    /** Stored on every summary, e.g. {@code mock}. */
    String name();

    String model();

    SummaryOutput summarize(Request request);

    /**
     * @param prompt    the rendered prompt ({@link SummaryPrompt#render})
     * @param tasks     the publication's tasks, the only tasks the answer may cite
     * @param retrieved the snippets given to the model, the only resources the answer may cite
     */
    record Request(String promptVersion, String prompt, List<PublishedTask> tasks,
            List<SnippetRetriever.Retrieved> retrieved) {
    }
}
