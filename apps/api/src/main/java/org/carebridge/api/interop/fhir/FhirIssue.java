package org.carebridge.api.interop.fhir;

/**
 * One reason a bundle was refused: a stable code and the JSON pointer it refers to. Issues never
 * repeat the refused value, so they are safe to log and return.
 */
public record FhirIssue(String code, String path) implements Comparable<FhirIssue> {

    public static final String UNSUPPORTED_FHIR_VERSION = "unsupported_fhir_version";
    public static final String NOT_A_BUNDLE = "not_a_bundle";
    public static final String NOT_SYNTHETIC = "not_synthetic";
    public static final String EMPTY_BUNDLE = "empty_bundle";
    public static final String TOO_MANY_ENTRIES = "too_many_entries";
    public static final String TOO_MANY_TASKS = "too_many_tasks";
    public static final String INVALID_FULL_URL = "invalid_full_url";
    public static final String DUPLICATE_FULL_URL = "duplicate_full_url";
    public static final String UNSUPPORTED_RESOURCE = "unsupported_resource";
    public static final String PATIENT_COUNT = "patient_count";
    public static final String ENCOUNTER_COUNT = "encounter_count";
    public static final String FIELD_NOT_ALLOWED = "field_not_allowed";
    public static final String MISSING_IDENTIFIER = "missing_identifier";
    public static final String INVALID_IDENTIFIER = "invalid_identifier";
    public static final String DUPLICATE_IDENTIFIER = "duplicate_identifier";
    public static final String MISSING_VALUE = "missing_value";
    public static final String INVALID_VALUE = "invalid_value";
    public static final String UNSUPPORTED_VALUE = "unsupported_value";
    public static final String UNSUPPORTED_EXTENSION = "unsupported_extension";
    public static final String UNRESOLVED_REFERENCE = "unresolved_reference";
    public static final String WRONG_REFERENCE_TARGET = "wrong_reference_target";

    @Override
    public int compareTo(FhirIssue other) {
        int byPath = path.compareTo(other.path);
        return byPath != 0 ? byPath : code.compareTo(other.code);
    }
}
