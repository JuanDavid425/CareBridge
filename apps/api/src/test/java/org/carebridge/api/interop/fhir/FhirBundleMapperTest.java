package org.carebridge.api.interop.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FhirBundleMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PATIENT = "/entry/0/resource";
    private static final String ENCOUNTER = "/entry/1/resource";
    private static final String TASK = "/entry/2/resource";
    private static final String CANCELLED_TASK = "/entry/3/resource";

    private static ObjectNode sample() {
        try (InputStream in = FhirBundleMapperTest.class.getResourceAsStream("/fhir/synthetic-discharge-bundle.json")) {
            return (ObjectNode) JSON.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode at(ObjectNode bundle, String pointer) {
        return (ObjectNode) bundle.at(pointer);
    }

    private static List<FhirIssue> issuesAfter(Consumer<ObjectNode> change) {
        ObjectNode bundle = sample();
        change.accept(bundle);
        FhirMappingOutcome outcome = FhirBundleMapper.map("4.0.1", bundle);
        assertThat(outcome.accepted()).as("bundle should be refused").isFalse();
        return outcome.issues();
    }

    private static FhirIssue issue(String code, String path) {
        return new FhirIssue(code, path);
    }

    @Test
    void mapsTheSampleBundleWithProvenanceForEveryValue() {
        FhirMappingOutcome outcome = FhirBundleMapper.map("4.0.1", sample());

        assertThat(outcome.issues()).isEmpty();
        FhirMapping m = outcome.mapping();
        assertThat(m.rulesVersion()).isEqualTo("fhir-mapping.v1");
        assertThat(m.fhirRelease()).isEqualTo("R4");
        assertThat(m.patient()).isEqualTo(new FhirMapping.Patient("DEMO-PT-2101", "Rowan Fictus (DEMO)", "60-69"));
        assertThat(m.encounter()).isEqualTo(new FhirMapping.Encounter("DEMO-CASE-2101",
                LocalDate.parse("2026-11-06"), LocalDate.parse("2026-11-20")));
        assertThat(m.tasks()).containsExactly(
                new FhirMapping.Task("DEMO-TASK-2101", "follow_up_appointment", "Book the follow-up visit (DEMO)",
                        "Call the demo clinic line and pick a morning slot.\nBring the discharge letter.", "patient",
                        LocalDate.parse("2026-11-13"), "todo", null),
                new FhirMapping.Task("DEMO-TASK-2102", "equipment", "Arrange a shower chair (DEMO)", "", "care_team",
                        LocalDate.parse("2026-11-09"), "cancelled", "Equipment already at home (DEMO)"));

        // 3 patient + 3 encounter + 7 for the first task + 7 for the cancelled one (reason, no note).
        assertThat(m.provenance()).hasSize(20);
        assertThat(m.provenance()).contains(
                new FhirMapping.Provenance("patient.displayName", "Patient",
                        "urn:uuid:7c1b9a52-3d4e-4f60-8a71-0b2c3d4e5f60", "DEMO-PT-2101", PATIENT + "/name/0/text"),
                new FhirMapping.Provenance("case.followUpDue", "Encounter",
                        "urn:uuid:8d2c0b63-4e5f-4071-9b82-1c3d4e5f6071", "DEMO-CASE-2101",
                        ENCOUNTER + "/extension/0/valueDate"),
                new FhirMapping.Provenance("task[1].statusReason", "Task",
                        "urn:uuid:af4e2d85-6071-4293-9da4-3e5f60718293", "DEMO-TASK-2102",
                        CANCELLED_TASK + "/statusReason/text"));
        ObjectNode bundle = sample();
        for (FhirMapping.Provenance p : m.provenance()) {
            assertThat(bundle.at(p.pointer()).isMissingNode()).as(p.target()).isFalse();
        }
    }

    @Test
    void mappingIsDeterministic() {
        assertThat(FhirBundleMapper.map("4.0", sample())).isEqualTo(FhirBundleMapper.map("4.0.1", sample()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "3.0.2", "4.3.0", "5.0.0", "R4", "4"})
    void refusesOtherFhirVersions(String version) {
        assertThat(FhirBundleMapper.map(version, sample()).issues())
                .containsExactly(issue("unsupported_fhir_version", ""));
        assertThat(FhirBundleMapper.map(null, sample()).accepted()).isFalse();
    }

    @Test
    void refusesAnythingButASyntheticCollectionBundle() {
        assertThat(FhirBundleMapper.map("4.0.1", JSON.createObjectNode().put("resourceType", "Patient")).issues())
                .containsExactly(issue("not_a_bundle", "/resourceType"));
        assertThat(issuesAfter(b -> b.put("type", "transaction")))
                .containsExactly(issue("unsupported_value", "/type"));
        assertThat(issuesAfter(b -> b.remove("meta"))).containsExactly(issue("not_synthetic", "/meta/security"));
        assertThat(issuesAfter(b -> at(b, "/meta/security/0").put("code", "TREAT")))
                .containsExactly(issue("not_synthetic", "/meta/security"));
        assertThat(issuesAfter(b -> b.putArray("entry"))).containsExactly(issue("empty_bundle", "/entry"));
    }

    @Test
    void refusesUnknownFieldsWithoutEchoingTheirNames() {
        assertThat(issuesAfter(b -> at(b, PATIENT).put("birthDate", "1960-01-01")))
                .containsExactly(issue("field_not_allowed", PATIENT + "/birthDate"));
        assertThat(issuesAfter(b -> at(b, PATIENT).putArray("telecom")))
                .containsExactly(issue("field_not_allowed", PATIENT + "/telecom"));
        assertThat(issuesAfter(b -> at(b, PATIENT).put("Jane Real Name 555-0100", true)))
                .containsExactly(issue("field_not_allowed", PATIENT + "/*"));
        assertThat(issuesAfter(b -> at(b, TASK).putObject("owner")))
                .containsExactly(issue("field_not_allowed", TASK + "/owner"));
    }

    @Test
    void refusesResourcesWithoutTheCanonicalIdentifier() {
        assertThat(issuesAfter(b -> at(b, PATIENT).remove("identifier")))
                .containsExactly(issue("missing_identifier", PATIENT + "/identifier"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/identifier/0").put("system", "urn:oid:2.16.840.1")))
                .containsExactly(issue("missing_identifier", ENCOUNTER + "/identifier/0/system"));
        assertThat(issuesAfter(b -> at(b, TASK + "/identifier/0").put("value", "MRN-12345")))
                .containsExactly(issue("invalid_identifier", TASK + "/identifier/0/value"));
        assertThat(issuesAfter(b -> at(b, CANCELLED_TASK + "/identifier/0").put("value", "DEMO-TASK-2101")))
                .containsExactly(issue("duplicate_identifier", CANCELLED_TASK + "/identifier/0/value"));
    }

    @Test
    void refusesReferencesThatDoNotResolveInsideTheBundle() {
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/subject").put("reference", "Patient/123")))
                .containsExactly(issue("unresolved_reference", ENCOUNTER + "/subject/reference"));
        assertThat(issuesAfter(b -> at(b, TASK + "/for").put("reference",
                "urn:uuid:00000000-0000-4000-8000-000000000000")))
                .containsExactly(issue("unresolved_reference", TASK + "/for/reference"));
        assertThat(issuesAfter(b -> at(b, TASK + "/encounter").put("reference",
                "urn:uuid:7c1b9a52-3d4e-4f60-8a71-0b2c3d4e5f60")))
                .containsExactly(issue("wrong_reference_target", TASK + "/encounter/reference"));
        assertThat(issuesAfter(b -> at(b, TASK).remove("for")))
                .containsExactly(issue("missing_value", TASK + "/for/reference"));
    }

    @Test
    void refusesUnsupportedResourcesAndWrongCounts() {
        assertThat(issuesAfter(b -> ((ArrayNode) b.get("entry")).addObject()
                .put("fullUrl", "urn:uuid:b05f3e96-7182-43a4-8eb5-4f6071829304")
                .putObject("resource").put("resourceType", "DocumentReference")))
                .containsExactly(issue("unsupported_resource", "/entry/4/resource/resourceType"));
        assertThat(issuesAfter(b -> ((ArrayNode) b.get("entry")).add(b.get("entry").get(0).deepCopy())))
                .contains(issue("patient_count", "/entry"), issue("duplicate_full_url", "/entry/4/fullUrl"));
        assertThat(issuesAfter(b -> ((ArrayNode) b.get("entry")).remove(1)))
                .contains(issue("encounter_count", "/entry"));
        assertThat(issuesAfter(b -> at(b, "/entry/0").put("fullUrl", "Patient/1")))
                .contains(issue("invalid_full_url", "/entry/0/fullUrl"));
    }

    @Test
    void refusesTooManyTasksAndEntries() {
        assertThat(issuesAfter(b -> {
            ArrayNode entry = (ArrayNode) b.get("entry");
            for (int i = 0; i < 19; i++) {
                ObjectNode copy = entry.get(2).deepCopy();
                copy.put("fullUrl", String.format("urn:uuid:00000000-0000-4000-8000-%012d", i));
                ((ObjectNode) copy.at("/resource/identifier/0")).put("value", "DEMO-TASK-3" + (100 + i));
                entry.add(copy);
            }
        })).containsExactly(issue("too_many_tasks", "/entry"));
        assertThat(issuesAfter(b -> {
            ArrayNode entry = (ArrayNode) b.get("entry");
            while (entry.size() <= FhirMappingRules.MAX_ENTRIES) {
                entry.add(entry.get(2).deepCopy());
            }
        })).containsExactly(issue("too_many_entries", "/entry"));
    }

    @Test
    void appliesPatientAndEncounterRules() {
        assertThat(issuesAfter(b -> at(b, PATIENT + "/name/0").put("text", "Rowan Fictus")))
                .containsExactly(issue("invalid_value", PATIENT + "/name/0/text"));
        assertThat(issuesAfter(b -> at(b, PATIENT + "/extension/0").put("valueString", "62")))
                .containsExactly(issue("invalid_value", PATIENT + "/extension/0/valueString"));
        assertThat(issuesAfter(b -> at(b, PATIENT + "/extension/0").put("url", "http://example.org/race")))
                .containsExactly(issue("missing_value", PATIENT + "/extension"),
                        issue("unsupported_extension", PATIENT + "/extension/0/url"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER).put("status", "in-progress")))
                .containsExactly(issue("unsupported_value", ENCOUNTER + "/status"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/class").put("code", "EMER")))
                .containsExactly(issue("unsupported_value", ENCOUNTER + "/class"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/period").put("end", "2026-11-06T10:00:00Z")))
                .containsExactly(issue("invalid_value", ENCOUNTER + "/period/end"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/period").put("start", "2026-11-07")))
                .containsExactly(issue("invalid_value", ENCOUNTER + "/period/start"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/extension/0").put("valueDate", "2027-02-05")))
                .containsExactly(issue("invalid_value", ENCOUNTER + "/extension/0/valueDate"));
        assertThat(issuesAfter(b -> at(b, ENCOUNTER + "/extension/0").put("valueDate", "2026-02-30")))
                .containsExactly(issue("invalid_value", ENCOUNTER + "/extension/0/valueDate"));
    }

    @Test
    void appliesTaskRules() {
        assertThat(issuesAfter(b -> at(b, TASK).put("status", "draft")))
                .containsExactly(issue("unsupported_value", TASK + "/status"));
        assertThat(issuesAfter(b -> at(b, TASK).put("intent", "order")))
                .containsExactly(issue("unsupported_value", TASK + "/intent"));
        assertThat(issuesAfter(b -> at(b, TASK + "/code/coding/0").put("code", "surgery")))
                .containsExactly(issue("unsupported_value", TASK + "/code/coding/0"));
        assertThat(issuesAfter(b -> at(b, TASK + "/code/coding/0").put("code", "FOLLOW_UP_APPOINTMENT")))
                .containsExactly(issue("unsupported_value", TASK + "/code/coding/0"));
        assertThat(issuesAfter(b -> at(b, TASK).put("description", "Line one line two")))
                .containsExactly(issue("invalid_value", TASK + "/description"));
        assertThat(issuesAfter(b -> at(b, TASK).put("description", "x".repeat(121))))
                .containsExactly(issue("invalid_value", TASK + "/description"));
        assertThat(issuesAfter(b -> at(b, TASK + "/note/0").put("text", "Call‮back")))
                .containsExactly(issue("invalid_value", TASK + "/note/0/text"));
        assertThat(issuesAfter(b -> at(b, TASK).putObject("statusReason").put("text", "why")))
                .containsExactly(issue("field_not_allowed", TASK + "/statusReason"));
        assertThat(issuesAfter(b -> at(b, CANCELLED_TASK).remove("statusReason")))
                .containsExactly(issue("missing_value", CANCELLED_TASK + "/statusReason/text"));
        assertThat(issuesAfter(b -> at(b, TASK + "/extension/0").put("valueCode", "nurse")))
                .containsExactly(issue("unsupported_value", TASK + "/extension/0/valueCode"));
        assertThat(issuesAfter(b -> at(b, TASK).remove("restriction")))
                .containsExactly(issue("missing_value", TASK + "/restriction/period/end"));
    }

    @Test
    void collectsEveryIssueInPathOrder() {
        List<FhirIssue> issues = issuesAfter(b -> {
            at(b, TASK).put("intent", "order");
            at(b, PATIENT).put("birthDate", "1960-01-01");
            b.put("type", "batch");
        });
        assertThat(issues).containsExactly(
                issue("field_not_allowed", PATIENT + "/birthDate"),
                issue("unsupported_value", TASK + "/intent"),
                issue("unsupported_value", "/type"));
    }

    @Test
    void issuesNeverCarryTheRefusedText() throws IOException {
        String secret = "Jane Realperson";
        List<FhirIssue> issues = issuesAfter(b -> {
            at(b, PATIENT + "/name/0").put("text", secret);
            at(b, TASK).put("description", secret + "\u0007");
            at(b, PATIENT).put(secret, "x");
        });
        assertThat(JSON.writeValueAsString(issues)).doesNotContain("Jane").doesNotContain("Realperson");
        JsonNode tree = JSON.valueToTree(issues);
        assertThat(tree.size()).isEqualTo(3);
    }
}
