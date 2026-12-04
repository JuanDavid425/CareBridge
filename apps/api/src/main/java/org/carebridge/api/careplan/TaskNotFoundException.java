package org.carebridge.api.careplan;

/** No such task on this case. Mapped to 404 {@code not_found}. */
public class TaskNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TaskNotFoundException() {
        super("task not found");
    }
}
