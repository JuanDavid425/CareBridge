package org.carebridge.api.documents;

import java.util.Arrays;
import java.util.Optional;

/** What a source document is; mirrors the V5 CHECK on {@code source_documents.kind}. */
public enum DocumentKind {
    DISCHARGE_SUMMARY("discharge_summary"),
    NURSING_NOTE("nursing_note"),
    MEDICATION_LIST("medication_list"),
    THERAPY_NOTE("therapy_note"),
    OTHER("other");

    private final String code;

    DocumentKind(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Optional<DocumentKind> parse(String code) {
        return Arrays.stream(values()).filter(kind -> kind.code.equals(code)).findFirst();
    }
}
