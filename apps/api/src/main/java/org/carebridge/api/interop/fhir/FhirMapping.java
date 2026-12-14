package org.carebridge.api.interop.fhir;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * What a valid bundle maps to, before anything is stored. Every mapped value has a
 * {@link Provenance} entry naming the resource and JSON pointer it came from.
 */
public record FhirMapping(
        String rulesVersion,
        String fhirRelease,
        Patient patient,
        Encounter encounter,
        List<Task> tasks,
        List<Provenance> provenance) {

    public FhirMapping {
        Objects.requireNonNull(patient, "patient");
        Objects.requireNonNull(encounter, "encounter");
        tasks = List.copyOf(tasks);
        provenance = List.copyOf(provenance);
    }

    public record Patient(String reference, String displayName, String ageBand) {
    }

    public record Encounter(String reference, LocalDate dischargeDate, LocalDate followUpDue) {
    }

    /**
     * @param status       CareBridge task status code
     * @param statusReason only for cancelled tasks
     */
    public record Task(
            String reference,
            String kind,
            String title,
            String instructions,
            String audience,
            LocalDate dueDate,
            String status,
            String statusReason) {
    }

    /**
     * @param target     mapped field, e.g. {@code task[1].dueDate}
     * @param fullUrl    the source entry's {@code urn:uuid:} full URL
     * @param identifier the source resource's synthetic identifier value
     * @param pointer    JSON pointer of the source value inside the bundle
     */
    public record Provenance(String target, String resourceType, String fullUrl, String identifier, String pointer) {
    }
}
