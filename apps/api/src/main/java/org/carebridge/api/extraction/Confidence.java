package org.carebridge.api.extraction;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * The model's own estimate of how sure it is that the note asks for a task. A label for the
 * reviewer to weigh, not a probability and not a reason to skip review.
 */
public enum Confidence {
    LOW,
    MEDIUM,
    HIGH;

    public static Optional<Confidence> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(c -> c.code().equals(code.strip())).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
