package org.carebridge.api.summary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.HashSet;
import org.carebridge.api.careplan.PublishedTask;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Deterministic stand-in for a summary model: one statement per published task (who does what, by
 * when), then the text of each retrieved snippet citing the tasks it was retrieved for. It adds
 * nothing that is not in the plan or the library and goes through the same validation as a real
 * model, so demos and tests exercise the whole path.
 */
@Component
@ConditionalOnProperty(name = "carebridge.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockSummaryProvider implements SummaryProvider {

    public static final String NAME = "mock";
    public static final String MODEL = "carebridge-plan-template-1";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public SummaryOutput summarize(Request request) {
        List<SummaryOutput.Statement> out = new ArrayList<>();
        List<PublishedTask> ordered = request.tasks().stream()
                .sorted(Comparator.comparing(PublishedTask::dueDate).thenComparing(PublishedTask::taskId))
                .toList();
        for (PublishedTask t : ordered) {
            String text = lead(t.audience()) + ": " + t.title() + (t.status().equals("done") ? " (already done)" : "")
                    + " by " + t.dueDate() + ".";
            out.add(new SummaryOutput.Statement(text, List.of(t.taskId().toString()), List.of()));
        }
        Set<UUID> published = new HashSet<>();
        request.tasks().forEach(t -> published.add(t.taskId()));
        for (SnippetRetriever.Retrieved r : request.retrieved()) {
            if (out.size() >= SummaryValidator.MAX_STATEMENTS) {
                break;
            }
            List<String> ids = r.taskIds().stream().filter(published::contains).map(UUID::toString).toList();
            if (!ids.isEmpty()) {
                out.add(new SummaryOutput.Statement(r.snippet().text(), ids, List.of(r.snippet().ref())));
            }
        }
        return new SummaryOutput(out);
    }

    private static String lead(String audience) {
        return switch (audience) {
            case "caregiver" -> "Your caregiver";
            case "care_team" -> "Your care team";
            default -> "You";
        };
    }
}
