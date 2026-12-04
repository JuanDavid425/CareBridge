package org.carebridge.api.careplan;

import java.util.Map;
import java.util.TreeMap;

/**
 * The plan cannot be published as it stands: nothing to publish, or tasks missing what a published
 * task needs. Mapped to 409 with {@code fields} naming each task ({@code tasks.<id>.assigneeId}).
 */
public class PlanNotPublishableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public static final String PLAN_EMPTY = "plan_empty";
    public static final String PLAN_INCOMPLETE = "plan_incomplete";

    private final String code;
    private final transient Map<String, String> fields;

    public PlanNotPublishableException(String code, String message, Map<String, String> fields) {
        super(message);
        this.code = code;
        this.fields = new TreeMap<>(fields);
    }

    public String code() {
        return code;
    }

    public Map<String, String> fields() {
        return fields;
    }
}
