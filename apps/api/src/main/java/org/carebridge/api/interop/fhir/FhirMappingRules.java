package org.carebridge.api.interop.fhir;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The limited FHIR mapping CareBridge accepts: one synthetic R4 {@code collection} Bundle holding
 * exactly one Patient, one Encounter and up to {@value #MAX_TASKS} Tasks. Everything else is
 * refused, field by field, so the mapping can be read off these tables and
 * docs/interop/fhir-mapping.md (kept equal to them by a test).
 *
 * <p>This is not a FHIR server and not a conformance claim: no profiles, terminology services,
 * relative references, contained resources or other versions.
 */
public final class FhirMappingRules {

    /** Mapping rule set; recorded with every import so a later rule change is visible. */
    public static final String RULES_VERSION = "fhir-mapping.v1";

    /** Accepted {@code fhirVersion} values (MIME parameter or declared version) → release name. */
    public static final Map<String, String> SUPPORTED_VERSIONS = Map.of("4.0", "R4", "4.0.1", "R4");

    /** The security label every bundle must carry: HL7 "test health data". */
    public static final String SYNTHETIC_LABEL_SYSTEM = "http://terminology.hl7.org/CodeSystem/v3-ActReason";
    public static final String SYNTHETIC_LABEL_CODE = "HTEST";

    /** The only identifier system a resource may be matched by. */
    public static final String IDENTIFIER_SYSTEM = "https://carebridge.example/fhir/synthetic-id";
    public static final String TASK_KIND_SYSTEM = "https://carebridge.example/fhir/CodeSystem/task-kind";
    public static final String ENCOUNTER_CLASS_SYSTEM = "http://terminology.hl7.org/CodeSystem/v3-ActCode";
    public static final String ENCOUNTER_CLASS_CODE = "IMP";

    private static final String EXT = "https://carebridge.example/fhir/StructureDefinition/";
    public static final String AGE_BAND_EXTENSION = EXT + "age-band";
    public static final String FOLLOW_UP_DUE_EXTENSION = EXT + "follow-up-due";
    public static final String AUDIENCE_EXTENSION = EXT + "task-audience";

    public static final int MAX_ENTRIES = 50;
    public static final int MAX_TASKS = 20;
    public static final int MAX_DISPLAY_NAME = 120;
    public static final int MAX_TITLE = 120;
    public static final int MAX_INSTRUCTIONS = 1000;
    public static final int MAX_STATUS_REASON = 500;
    public static final int MAX_FOLLOW_UP_DAYS = 90;

    public static final Pattern FULL_URL =
            Pattern.compile("^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    /** Identifier value formats per resource type; the same formats the case registry uses. */
    public static final Map<String, Pattern> IDENTIFIER_FORMATS = Map.of(
            "Patient", Pattern.compile("^DEMO-PT-[0-9]{3,9}$"),
            "Encounter", Pattern.compile("^DEMO-CASE-[0-9]{3,9}$"),
            "Task", Pattern.compile("^DEMO-TASK-[0-9]{3,9}$"));

    /** Top-level fields allowed per resource; anything else is {@code field_not_allowed}. */
    public static final Map<String, Set<String>> ALLOWED_FIELDS = Map.of(
            "Bundle", Set.of("resourceType", "id", "meta", "type", "entry"),
            "Patient", Set.of("resourceType", "id", "identifier", "name", "extension"),
            "Encounter", Set.of("resourceType", "id", "identifier", "status", "class", "subject", "period", "extension"),
            "Task", Set.of("resourceType", "id", "identifier", "status", "statusReason", "intent", "code",
                    "description", "note", "for", "encounter", "restriction", "extension"));

    /** FHIR Task.status → CareBridge task status. Statuses not listed are {@code unsupported_value}. */
    public static final Map<String, String> TASK_STATUS = Map.of(
            "requested", "todo",
            "accepted", "todo",
            "in-progress", "in_progress",
            "completed", "done",
            "cancelled", "cancelled");

    /** One supported field: where it is read, what it becomes, and the rule it must satisfy. */
    public record FieldMapping(String resourceType, String fhirPath, String target, String rule) {
    }

    public static final List<FieldMapping> FIELD_MAPPINGS = List.of(
            new FieldMapping("Patient", "identifier[0].value", "patient.reference",
                    "system " + IDENTIFIER_SYSTEM + ", DEMO-PT-nnn"),
            new FieldMapping("Patient", "name[0].text", "patient.displayName",
                    "ends with \" (DEMO)\", at most 120 characters"),
            new FieldMapping("Patient", "extension(age-band).valueString", "patient.ageBand",
                    "one of the CareBridge age bands"),
            new FieldMapping("Encounter", "identifier[0].value", "case.reference",
                    "system " + IDENTIFIER_SYSTEM + ", DEMO-CASE-nnn"),
            new FieldMapping("Encounter", "period.end", "case.dischargeDate", "date YYYY-MM-DD"),
            new FieldMapping("Encounter", "extension(follow-up-due).valueDate", "case.followUpDue",
                    "date 0-90 days after period.end"),
            new FieldMapping("Task", "identifier[0].value", "task.reference",
                    "system " + IDENTIFIER_SYSTEM + ", DEMO-TASK-nnn"),
            new FieldMapping("Task", "code.coding[0].code", "task.kind", "a CareBridge task kind, system task-kind"),
            new FieldMapping("Task", "description", "task.title", "one line, at most 120 characters"),
            new FieldMapping("Task", "note[0].text", "task.instructions", "optional, at most 1000 characters"),
            new FieldMapping("Task", "extension(task-audience).valueCode", "task.audience",
                    "patient, caregiver or care_team"),
            new FieldMapping("Task", "restriction.period.end", "task.dueDate", "date YYYY-MM-DD"),
            new FieldMapping("Task", "status", "task.status", "see the status table"),
            new FieldMapping("Task", "statusReason.text", "task.statusReason",
                    "required for cancelled, refused otherwise"));

    /** Fields that must be present but carry no value into CareBridge. */
    public static final List<FieldMapping> CHECKED_ONLY = List.of(
            new FieldMapping("Bundle", "type", "-", "collection"),
            new FieldMapping("Bundle", "meta.security", "-", "contains " + SYNTHETIC_LABEL_CODE),
            new FieldMapping("Encounter", "status", "-", "finished"),
            new FieldMapping("Encounter", "class", "-", ENCOUNTER_CLASS_CODE + " (inpatient)"),
            new FieldMapping("Encounter", "subject.reference", "-", "the bundle's Patient"),
            new FieldMapping("Task", "intent", "-", "plan"),
            new FieldMapping("Task", "for.reference", "-", "the bundle's Patient"),
            new FieldMapping("Task", "encounter.reference", "-", "the bundle's Encounter"));

    /** Resource types refused on purpose, with the reason given in the documentation. */
    public static final Map<String, String> UNSUPPORTED_RESOURCES = Map.of(
            "DocumentReference", "notes are uploaded as synthetic text files, never imported",
            "CarePlan", "plans are built and published by reviewers in CareBridge",
            "Observation", "CareBridge stores no clinical measurements",
            "Condition", "CareBridge stores no diagnoses",
            "MedicationRequest", "medication tasks are coordination reminders, not orders",
            "Practitioner", "staff accounts come from CareBridge identity, not imports",
            "Organization", "care units are configured in CareBridge");

    private FhirMappingRules() {
    }
}
