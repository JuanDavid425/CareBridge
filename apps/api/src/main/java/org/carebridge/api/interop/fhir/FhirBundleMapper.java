package org.carebridge.api.interop.fhir;

import static org.carebridge.api.interop.fhir.FhirIssue.*;
import static org.carebridge.api.interop.fhir.FhirMappingRules.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.cases.AgeBands;

/**
 * Applies {@link FhirMappingRules} to a parsed bundle. Pure: no I/O, no clock, no database. All
 * issues are collected (not just the first) and the bundle maps only when there are none, so an
 * import is all or nothing.
 */
public final class FhirBundleMapper {

    private static final Pattern DATE = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");
    private static final Pattern SAFE_KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,63}$");
    private static final String DEMO_SUFFIX = " (DEMO)";

    /** Expected value[x] field per supported extension URL. */
    private static final Map<String, String> EXTENSION_VALUE = Map.of(
            AGE_BAND_EXTENSION, "valueString",
            FOLLOW_UP_DUE_EXTENSION, "valueDate",
            AUDIENCE_EXTENSION, "valueCode");

    private record Entry(int index, String fullUrl, String type, JsonNode resource, String path) {
    }

    private record Located(JsonNode node, String path) {
    }

    private final List<FhirIssue> issues = new ArrayList<>();
    private final List<FhirMapping.Provenance> provenance = new ArrayList<>();
    private final Map<String, String> typeByFullUrl = new HashMap<>();

    private FhirBundleMapper() {
    }

    /**
     * @param fhirVersion the declared FHIR version (e.g. the {@code fhirVersion} MIME parameter)
     */
    public static FhirMappingOutcome map(String fhirVersion, JsonNode bundle) {
        return new FhirBundleMapper().run(fhirVersion, bundle);
    }

    private FhirMappingOutcome run(String fhirVersion, JsonNode bundle) {
        String release = fhirVersion == null ? null : SUPPORTED_VERSIONS.get(fhirVersion.strip());
        if (release == null) {
            return refused(UNSUPPORTED_FHIR_VERSION, "");
        }
        if (bundle == null || !bundle.isObject() || !"Bundle".equals(bundle.path("resourceType").asText(null))) {
            return refused(NOT_A_BUNDLE, "/resourceType");
        }
        onlyFields(bundle, "", ALLOWED_FIELDS.get("Bundle"));
        if (!bundle.has("type")) {
            issue(MISSING_VALUE, "/type");
        } else if (!"collection".equals(bundle.get("type").asText(null)) || !bundle.get("type").isTextual()) {
            issue(UNSUPPORTED_VALUE, "/type");
        }
        checkSyntheticLabel(bundle.get("meta"));

        List<Entry> entries = entries(bundle.get("entry"));
        List<Entry> patients = ofType(entries, "Patient");
        List<Entry> encounters = ofType(entries, "Encounter");
        List<Entry> tasks = ofType(entries, "Task");
        if (!entries.isEmpty() && patients.size() != 1) {
            issue(PATIENT_COUNT, "/entry");
        }
        if (!entries.isEmpty() && encounters.size() != 1) {
            issue(ENCOUNTER_COUNT, "/entry");
        }
        if (tasks.size() > MAX_TASKS) {
            issue(TOO_MANY_TASKS, "/entry");
        }

        FhirMapping.Patient patient = null;
        for (Entry e : patients) {
            patient = patient(e);
        }
        FhirMapping.Encounter encounter = null;
        for (Entry e : encounters) {
            encounter = encounter(e);
        }
        List<FhirMapping.Task> mappedTasks = new ArrayList<>();
        Set<String> taskReferences = new HashSet<>();
        for (Entry e : tasks) {
            FhirMapping.Task task = task(e, mappedTasks.size());
            if (task != null) {
                if (task.reference() != null && !taskReferences.add(task.reference())) {
                    issue(DUPLICATE_IDENTIFIER, e.path() + "/identifier/0/value");
                }
                mappedTasks.add(task);
            }
        }
        if (!issues.isEmpty() || patient == null || encounter == null) {
            if (issues.isEmpty()) {
                issue(EMPTY_BUNDLE, "/entry");
            }
            return new FhirMappingOutcome(null, issues);
        }
        return new FhirMappingOutcome(
                new FhirMapping(RULES_VERSION, release, patient, encounter, mappedTasks, provenance), List.of());
    }

    // ---- bundle structure -------------------------------------------------------------------

    private void checkSyntheticLabel(JsonNode meta) {
        if (meta == null || !meta.isObject()) {
            issue(NOT_SYNTHETIC, "/meta/security");
            return;
        }
        onlyFields(meta, "/meta", Set.of("security", "lastUpdated"));
        boolean labelled = false;
        JsonNode security = meta.get("security");
        if (security != null && security.isArray()) {
            for (JsonNode coding : security) {
                labelled |= SYNTHETIC_LABEL_SYSTEM.equals(coding.path("system").asText(null))
                        && SYNTHETIC_LABEL_CODE.equals(coding.path("code").asText(null));
            }
        }
        if (!labelled) {
            issue(NOT_SYNTHETIC, "/meta/security");
        }
    }

    private List<Entry> entries(JsonNode entry) {
        List<Entry> entries = new ArrayList<>();
        if (entry == null || !entry.isArray() || entry.isEmpty()) {
            issue(EMPTY_BUNDLE, "/entry");
            return entries;
        }
        if (entry.size() > MAX_ENTRIES) {
            issue(TOO_MANY_ENTRIES, "/entry");
            return entries;
        }
        for (int i = 0; i < entry.size(); i++) {
            String at = "/entry/" + i;
            JsonNode item = entry.get(i);
            if (!item.isObject()) {
                issue(INVALID_VALUE, at);
                continue;
            }
            onlyFields(item, at, Set.of("fullUrl", "resource"));
            String fullUrl = item.path("fullUrl").isTextual() ? item.get("fullUrl").asText() : null;
            if (fullUrl == null || !FULL_URL.matcher(fullUrl).matches()) {
                issue(INVALID_FULL_URL, at + "/fullUrl");
                fullUrl = null;
            }
            JsonNode resource = item.get("resource");
            String type = resource != null && resource.isObject() ? resource.path("resourceType").asText(null) : null;
            if (type == null) {
                issue(MISSING_VALUE, at + "/resource/resourceType");
                continue;
            }
            if (fullUrl != null && typeByFullUrl.putIfAbsent(fullUrl, type) != null) {
                issue(DUPLICATE_FULL_URL, at + "/fullUrl");
            }
            if (!IDENTIFIER_FORMATS.containsKey(type)) {
                issue(UNSUPPORTED_RESOURCE, at + "/resource/resourceType");
                continue;
            }
            entries.add(new Entry(i, fullUrl, type, resource, at + "/resource"));
        }
        return entries;
    }

    private static List<Entry> ofType(List<Entry> entries, String type) {
        return entries.stream().filter(e -> e.type().equals(type)).toList();
    }

    // ---- resources ----------------------------------------------------------------------------

    private FhirMapping.Patient patient(Entry e) {
        onlyFields(e.resource(), e.path(), ALLOWED_FIELDS.get("Patient"));
        String reference = identifier(e);
        record(e, "patient.reference", reference, "/identifier/0/value");

        String name = null;
        Located nameNode = single(e.resource(), e.path(), "name");
        if (nameNode != null) {
            onlyFields(nameNode.node(), nameNode.path(), Set.of("text"));
            name = text(nameNode.node().get("text"), nameNode.path() + "/text", MAX_DISPLAY_NAME, false);
            if (name != null && (!name.endsWith(DEMO_SUFFIX) || name.length() == DEMO_SUFFIX.length())) {
                issue(INVALID_VALUE, nameNode.path() + "/text");
                name = null;
            }
            record(e, "patient.displayName", name, nameNode.path().substring(e.path().length()) + "/text");
        }

        Map<String, Located> ext = extensions(e, Set.of(AGE_BAND_EXTENSION));
        String ageBand = null;
        Located band = ext.get(AGE_BAND_EXTENSION);
        if (band == null) {
            issue(MISSING_VALUE, e.path() + "/extension");
        } else if (!band.node().isTextual() || !AgeBands.isValid(band.node().asText())) {
            issue(INVALID_VALUE, band.path());
        } else {
            ageBand = band.node().asText();
            record(e, "patient.ageBand", ageBand, band.path().substring(e.path().length()));
        }
        return reference == null || name == null || ageBand == null
                ? null : new FhirMapping.Patient(reference, name, ageBand);
    }

    private FhirMapping.Encounter encounter(Entry e) {
        JsonNode r = e.resource();
        onlyFields(r, e.path(), ALLOWED_FIELDS.get("Encounter"));
        String reference = identifier(e);
        record(e, "case.reference", reference, "/identifier/0/value");

        expectText(r, e.path(), "status", "finished");
        JsonNode cls = r.get("class");
        if (cls == null) {
            issue(MISSING_VALUE, e.path() + "/class");
        } else {
            onlyFields(cls, e.path() + "/class", Set.of("system", "code", "display"));
            if (!ENCOUNTER_CLASS_SYSTEM.equals(cls.path("system").asText(null))
                    || !ENCOUNTER_CLASS_CODE.equals(cls.path("code").asText(null))) {
                issue(UNSUPPORTED_VALUE, e.path() + "/class");
            }
        }
        reference(r.get("subject"), e.path() + "/subject", "Patient");

        LocalDate discharge = null;
        JsonNode period = r.get("period");
        if (period == null || !period.isObject()) {
            issue(MISSING_VALUE, e.path() + "/period/end");
        } else {
            onlyFields(period, e.path() + "/period", Set.of("start", "end"));
            discharge = date(period.get("end"), e.path() + "/period/end");
            record(e, "case.dischargeDate", discharge, "/period/end");
            if (period.has("start")) {
                LocalDate start = date(period.get("start"), e.path() + "/period/start");
                if (start != null && discharge != null && start.isAfter(discharge)) {
                    issue(INVALID_VALUE, e.path() + "/period/start");
                }
            }
        }

        LocalDate followUp = null;
        Located due = extensions(e, Set.of(FOLLOW_UP_DUE_EXTENSION)).get(FOLLOW_UP_DUE_EXTENSION);
        if (due == null) {
            issue(MISSING_VALUE, e.path() + "/extension");
        } else {
            followUp = date(due.node(), due.path());
            if (followUp != null && discharge != null
                    && (followUp.isBefore(discharge) || followUp.isAfter(discharge.plusDays(MAX_FOLLOW_UP_DAYS)))) {
                issue(INVALID_VALUE, due.path());
                followUp = null;
            }
            record(e, "case.followUpDue", followUp, due.path().substring(e.path().length()));
        }
        return reference == null || discharge == null || followUp == null
                ? null : new FhirMapping.Encounter(reference, discharge, followUp);
    }

    private FhirMapping.Task task(Entry e, int n) {
        JsonNode r = e.resource();
        String p = e.path();
        String t = "task[" + n + "].";
        onlyFields(r, p, ALLOWED_FIELDS.get("Task"));
        String reference = identifier(e);
        record(e, t + "reference", reference, "/identifier/0/value");

        expectText(r, p, "intent", "plan");
        reference(r.get("for"), p + "/for", "Patient");
        reference(r.get("encounter"), p + "/encounter", "Encounter");

        String status = null;
        if (!r.has("status")) {
            issue(MISSING_VALUE, p + "/status");
        } else if (!r.get("status").isTextual() || !TASK_STATUS.containsKey(r.get("status").asText())) {
            issue(UNSUPPORTED_VALUE, p + "/status");
        } else {
            status = TASK_STATUS.get(r.get("status").asText());
            record(e, t + "status", status, "/status");
        }

        String statusReason = null;
        if ("cancelled".equals(status)) {
            JsonNode reason = r.get("statusReason");
            if (reason == null || !reason.isObject()) {
                issue(MISSING_VALUE, p + "/statusReason/text");
            } else {
                onlyFields(reason, p + "/statusReason", Set.of("text"));
                statusReason = text(reason.get("text"), p + "/statusReason/text", MAX_STATUS_REASON, false);
                record(e, t + "statusReason", statusReason, "/statusReason/text");
            }
        } else if (r.has("statusReason")) {
            issue(FIELD_NOT_ALLOWED, p + "/statusReason");
        }

        String kind = null;
        JsonNode code = r.get("code");
        if (code == null || !code.isObject()) {
            issue(MISSING_VALUE, p + "/code");
        } else {
            onlyFields(code, p + "/code", Set.of("coding", "text"));
            Located coding = single(code, p + "/code", "coding");
            if (coding != null) {
                onlyFields(coding.node(), coding.path(), Set.of("system", "code", "display"));
                String value = coding.node().path("code").asText(null);
                if (!TASK_KIND_SYSTEM.equals(coding.node().path("system").asText(null)) || value == null
                        || TaskKind.parse(value).filter(k -> k.code().equals(value)).isEmpty()) {
                    issue(UNSUPPORTED_VALUE, coding.path());
                } else {
                    kind = value;
                    record(e, t + "kind", kind, "/code/coding/0/code");
                }
            }
        }

        String title = text(r.get("description"), p + "/description", MAX_TITLE, false);
        record(e, t + "title", title, "/description");

        String instructions = "";
        if (r.has("note")) {
            Located note = single(r, p, "note");
            instructions = null;
            if (note != null) {
                onlyFields(note.node(), note.path(), Set.of("text"));
                instructions = text(note.node().get("text"), note.path() + "/text", MAX_INSTRUCTIONS, true);
                record(e, t + "instructions", instructions, "/note/0/text");
            }
        }

        LocalDate due = null;
        JsonNode restriction = r.get("restriction");
        JsonNode period = restriction == null ? null : restriction.get("period");
        if (restriction == null || !restriction.isObject() || period == null || !period.isObject()) {
            issue(MISSING_VALUE, p + "/restriction/period/end");
        } else {
            onlyFields(restriction, p + "/restriction", Set.of("period"));
            onlyFields(period, p + "/restriction/period", Set.of("end"));
            due = date(period.get("end"), p + "/restriction/period/end");
            record(e, t + "dueDate", due, "/restriction/period/end");
        }

        String audience = null;
        Located aud = extensions(e, Set.of(AUDIENCE_EXTENSION)).get(AUDIENCE_EXTENSION);
        if (aud == null) {
            issue(MISSING_VALUE, p + "/extension");
        } else if (!aud.node().isTextual()
                || TaskAudience.parse(aud.node().asText()).filter(a -> a.code().equals(aud.node().asText())).isEmpty()) {
            issue(UNSUPPORTED_VALUE, aud.path());
        } else {
            audience = aud.node().asText();
            record(e, t + "audience", audience, aud.path().substring(p.length()));
        }

        if (reference == null || status == null || kind == null || title == null || instructions == null
                || due == null || audience == null || ("cancelled".equals(status) && statusReason == null)) {
            return null;
        }
        return new FhirMapping.Task(reference, kind, title, instructions, audience, due, status, statusReason);
    }

    // ---- field helpers ------------------------------------------------------------------------

    /** The one synthetic identifier value, or null with an issue. */
    private String identifier(Entry e) {
        String at = e.path() + "/identifier";
        JsonNode ids = e.resource().get("identifier");
        if (ids == null || !ids.isArray() || ids.isEmpty()) {
            issue(MISSING_IDENTIFIER, at);
            return null;
        }
        if (ids.size() > 1) {
            issue(INVALID_IDENTIFIER, at);
            return null;
        }
        JsonNode id = ids.get(0);
        if (!id.isObject() || !IDENTIFIER_SYSTEM.equals(id.path("system").asText(null))) {
            issue(MISSING_IDENTIFIER, at + "/0/system");
            return null;
        }
        onlyFields(id, at + "/0", Set.of("system", "value"));
        JsonNode value = id.get("value");
        if (value == null || !value.isTextual() || !IDENTIFIER_FORMATS.get(e.type()).matcher(value.asText()).matches()) {
            issue(INVALID_IDENTIFIER, at + "/0/value");
            return null;
        }
        return value.asText();
    }

    /** Supported extensions by URL; unknown, repeated or malformed ones are issues. */
    private Map<String, Located> extensions(Entry e, Set<String> allowed) {
        Map<String, Located> found = new LinkedHashMap<>();
        JsonNode list = e.resource().get("extension");
        if (list == null) {
            return found;
        }
        if (!list.isArray()) {
            issue(INVALID_VALUE, e.path() + "/extension");
            return found;
        }
        for (int i = 0; i < list.size(); i++) {
            String at = e.path() + "/extension/" + i;
            JsonNode ext = list.get(i);
            String url = ext.path("url").asText(null);
            if (url == null || !allowed.contains(url)) {
                issue(UNSUPPORTED_EXTENSION, at + "/url");
                continue;
            }
            String valueField = EXTENSION_VALUE.get(url);
            onlyFields(ext, at, Set.of("url", valueField));
            if (found.containsKey(url)) {
                issue(INVALID_VALUE, at + "/url");
                continue;
            }
            if (!ext.has(valueField)) {
                issue(MISSING_VALUE, at + "/" + valueField);
                continue;
            }
            found.put(url, new Located(ext.get(valueField), at + "/" + valueField));
        }
        return found;
    }

    /** A one-element array field's element, or null with an issue. */
    private Located single(JsonNode parent, String parentPath, String field) {
        JsonNode list = parent.get(field);
        if (list == null) {
            issue(MISSING_VALUE, parentPath + "/" + field);
            return null;
        }
        if (!list.isArray() || list.size() != 1 || !list.get(0).isObject()) {
            issue(INVALID_VALUE, parentPath + "/" + field);
            return null;
        }
        return new Located(list.get(0), parentPath + "/" + field + "/0");
    }

    /** A reference that must point at an entry of the given type by its {@code urn:uuid:} full URL. */
    private void reference(JsonNode node, String path, String expectedType) {
        if (node == null || !node.isObject() || !node.path("reference").isTextual()) {
            issue(MISSING_VALUE, path + "/reference");
            return;
        }
        onlyFields(node, path, Set.of("reference"));
        String type = typeByFullUrl.get(node.get("reference").asText());
        if (type == null) {
            issue(UNRESOLVED_REFERENCE, path + "/reference");
        } else if (!type.equals(expectedType)) {
            issue(WRONG_REFERENCE_TARGET, path + "/reference");
        }
    }

    private void expectText(JsonNode r, String path, String field, String expected) {
        JsonNode value = r.get(field);
        if (value == null) {
            issue(MISSING_VALUE, path + "/" + field);
        } else if (!value.isTextual() || !expected.equals(value.asText())) {
            issue(UNSUPPORTED_VALUE, path + "/" + field);
        }
    }

    private LocalDate date(JsonNode node, String path) {
        if (node == null) {
            issue(MISSING_VALUE, path);
            return null;
        }
        if (!node.isTextual() || !DATE.matcher(node.asText()).matches()) {
            issue(INVALID_VALUE, path);
            return null;
        }
        try {
            return LocalDate.parse(node.asText());
        } catch (DateTimeParseException ex) {
            issue(INVALID_VALUE, path);
            return null;
        }
    }

    /**
     * Stripped text: non-blank, within {@code max} UTF-16 units (the same measure the case and plan
     * APIs use), no control, format or line/paragraph separator characters except {@code \n} where
     * allowed.
     */
    private String text(JsonNode node, String path, int max, boolean multiLine) {
        if (node == null) {
            issue(MISSING_VALUE, path);
            return null;
        }
        String value = node.isTextual() ? node.asText().strip() : null;
        if (value == null || value.isEmpty() || value.length() > max
                || value.codePoints().anyMatch(c -> !(multiLine && c == '\n') && unsafe(c))) {
            issue(INVALID_VALUE, path);
            return null;
        }
        return value;
    }

    private static boolean unsafe(int c) {
        int type = Character.getType(c);
        return Character.isISOControl(c) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    private void onlyFields(JsonNode node, String path, Set<String> allowed) {
        if (!node.isObject()) {
            issue(INVALID_VALUE, path);
            return;
        }
        for (Iterator<String> names = node.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!allowed.contains(name)) {
                // Never echo an arbitrary key: it could carry the very text we refuse.
                issue(FIELD_NOT_ALLOWED, path + "/" + (SAFE_KEY.matcher(name).matches() ? name : "*"));
            }
        }
    }

    private void record(Entry e, String target, Object value, String relativePointer) {
        if (value != null) {
            String identifier = e.resource().path("identifier").path(0).path("value").asText(null);
            provenance.add(new FhirMapping.Provenance(target, e.type(), e.fullUrl(), identifier,
                    e.path() + relativePointer));
        }
    }

    private void issue(String code, String path) {
        issues.add(new FhirIssue(code, path));
    }

    private static FhirMappingOutcome refused(String code, String path) {
        return new FhirMappingOutcome(null, List.of(new FhirIssue(code, path)));
    }
}
