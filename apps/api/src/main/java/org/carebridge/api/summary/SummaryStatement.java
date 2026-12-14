package org.carebridge.api.summary;

import java.util.List;
import java.util.UUID;

/**
 * One validated statement of a stored summary: its text and the published tasks and reviewed
 * snippets ({@code EDU-…@n}) it is grounded in.
 */
public record SummaryStatement(String text, List<UUID> taskIds, List<String> resourceIds) {

    public SummaryStatement {
        taskIds = List.copyOf(taskIds);
        resourceIds = List.copyOf(resourceIds);
    }
}
