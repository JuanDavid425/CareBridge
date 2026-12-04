package org.carebridge.api.careplan;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** What a plan task is about. The same list bounds what extraction may propose later (V6 CHECKs). */
public enum TaskKind {
    FOLLOW_UP_APPOINTMENT,
    MEDICATION_REVIEW,
    EDUCATION,
    HOME_CARE,
    EQUIPMENT,
    OTHER;

    public static Optional<TaskKind> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(k -> k.code().equals(code.strip())).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
