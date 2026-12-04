package org.carebridge.api.careplan;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** Who carries a task out: the patient, their caregiver, or the care team itself. */
public enum TaskAudience {
    PATIENT,
    CAREGIVER,
    CARE_TEAM;

    public static Optional<TaskAudience> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(a -> a.code().equals(code.strip())).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
