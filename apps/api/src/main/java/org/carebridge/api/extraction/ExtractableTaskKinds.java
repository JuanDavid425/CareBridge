package org.carebridge.api.extraction;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.carebridge.api.careplan.TaskKind;

/**
 * The task kinds a model may propose, listed explicitly. {@link TaskKind#OTHER} is left out: a task
 * that fits no kind is a judgement for a person, so it is written by hand, never proposed. New
 * plan kinds stay out of extraction until they are added here (and to the prompt version).
 */
public final class ExtractableTaskKinds {

    public static final Set<TaskKind> ALLOWED = Collections.unmodifiableSet(EnumSet.of(
            TaskKind.FOLLOW_UP_APPOINTMENT,
            TaskKind.MEDICATION_REVIEW,
            TaskKind.EDUCATION,
            TaskKind.HOME_CARE,
            TaskKind.EQUIPMENT));

    private ExtractableTaskKinds() {
    }

    /** The allowed kind with this code, or empty for an unknown or excluded one. */
    public static Optional<TaskKind> parse(String code) {
        return TaskKind.parse(code).filter(ALLOWED::contains);
    }

    /** Codes in declaration order, as the prompt lists them. */
    public static List<String> codes() {
        return ALLOWED.stream().map(TaskKind::code).toList();
    }
}
