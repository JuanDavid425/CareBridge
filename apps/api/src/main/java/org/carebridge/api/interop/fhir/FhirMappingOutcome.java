package org.carebridge.api.interop.fhir;

import java.util.List;

/** Either a complete mapping or the full, sorted list of issues — never part of a bundle. */
public record FhirMappingOutcome(FhirMapping mapping, List<FhirIssue> issues) {

    public FhirMappingOutcome {
        issues = issues.stream().sorted().distinct().toList();
        if ((mapping == null) == issues.isEmpty()) {
            throw new IllegalArgumentException("an outcome has a mapping or issues, not both");
        }
    }

    public boolean accepted() {
        return mapping != null;
    }
}
