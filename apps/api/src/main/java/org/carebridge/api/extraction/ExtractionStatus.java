package org.carebridge.api.extraction;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** queued → running → succeeded | failed (a queued job can also fail). Finished jobs never change. */
public enum ExtractionStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED;

    public static Optional<ExtractionStatus> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(s -> s.code().equals(code)).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean isFinished() {
        return this == SUCCEEDED || this == FAILED;
    }
}
