# FHIR mapping rules (`fhir-mapping.v1`)

CareBridge can read **one narrow, synthetic FHIR shape**: a Bundle describing one discharge — a
Patient, the inpatient Encounter that ended with the discharge, and the follow-up Tasks. These
rules say exactly what is read, what it becomes and what is refused. They live in
`apps/api/src/main/java/org/carebridge/api/interop/fhir/FhirMappingRules.java`; the tables between
the `fhir-…` markers below are checked against that class by `FhirMappingDocTest`.

This is **not** a FHIR server, not a conformance statement and not an EHR integration. There are no
profiles, terminology lookups, `_include`s, contained resources, relative references or writes back.
Real records are out of scope: a bundle without the synthetic label is refused before anything else
is read (see [../security/synthetic-data-policy.md](../security/synthetic-data-policy.md)).

The rules are a pure function (`FhirBundleMapper.map(fhirVersion, bundle)`): no database, clock or
network. The import endpoint (next step) will call it and store nothing unless it returns a mapping.

## Supported versions

<!-- fhir-versions:start -->
| `fhirVersion` | Release |
|---|---|
| 4.0 | R4 |
| 4.0.1 | R4 |
<!-- fhir-versions:end -->

Anything else (DSTU2/STU3, R4B `4.3.0`, R5 `5.0.0`, release names like `R4`, or no version) is
`unsupported_fhir_version`. The version comes from the request (the `fhirVersion` parameter of
`application/fhir+json`), because a Bundle does not carry one.

## Bundle shape

- `resourceType` `Bundle`, `type` `collection`. Transactions, batches and searchsets are refused:
  CareBridge never applies FHIR operations, it only reads values.
- `meta.security` must contain `http://terminology.hl7.org/CodeSystem/v3-ActReason|HTEST`
  ("test health data"). Without it: `not_synthetic`.
- 1–50 entries; exactly one Patient, exactly one Encounter, at most 20 Tasks.
- Every entry has a `fullUrl` of the form `urn:uuid:<lower-case UUID>`, unique in the bundle.
  References (`subject`, `for`, `encounter`) must use one of those full URLs. `Patient/123`,
  absolute URLs and references to other bundles are `unresolved_reference`; a reference to the wrong
  resource type is `wrong_reference_target`.
- Every resource has exactly one identifier with system
  `https://carebridge.example/fhir/synthetic-id` and a `DEMO-…` value. A resource identified only by
  a business identifier from another system (an MRN, an OID) is `missing_identifier`.
- Only the fields listed below are allowed. Any other field — `birthDate`, `telecom`, `address`,
  `gender`, `owner`, `meta.tag`, … — is `field_not_allowed`, so identifying data cannot slip in
  through a field CareBridge ignores. Unknown keys that are not plain names are reported as `*`.

## Field mapping

<!-- fhir-fields:start -->
| Resource | FHIR element | CareBridge field | Rule |
|---|---|---|---|
| Patient | identifier[0].value | patient.reference | system https://carebridge.example/fhir/synthetic-id, DEMO-PT-nnn |
| Patient | name[0].text | patient.displayName | ends with " (DEMO)", at most 120 characters |
| Patient | extension(age-band).valueString | patient.ageBand | one of the CareBridge age bands |
| Encounter | identifier[0].value | case.reference | system https://carebridge.example/fhir/synthetic-id, DEMO-CASE-nnn |
| Encounter | period.end | case.dischargeDate | date YYYY-MM-DD |
| Encounter | extension(follow-up-due).valueDate | case.followUpDue | date 0-90 days after period.end |
| Task | identifier[0].value | task.reference | system https://carebridge.example/fhir/synthetic-id, DEMO-TASK-nnn |
| Task | code.coding[0].code | task.kind | a CareBridge task kind, system task-kind |
| Task | description | task.title | one line, at most 120 characters |
| Task | note[0].text | task.instructions | optional, at most 1000 characters |
| Task | extension(task-audience).valueCode | task.audience | patient, caregiver or care_team |
| Task | restriction.period.end | task.dueDate | date YYYY-MM-DD |
| Task | status | task.status | see the status table |
| Task | statusReason.text | task.statusReason | required for cancelled, refused otherwise |
<!-- fhir-fields:end -->

Checked but not stored:

<!-- fhir-checked:start -->
| Resource | FHIR element | Must be |
|---|---|---|
| Bundle | type | collection |
| Bundle | meta.security | contains HTEST |
| Encounter | status | finished |
| Encounter | class | IMP (inpatient) |
| Encounter | subject.reference | the bundle's Patient |
| Task | intent | plan |
| Task | for.reference | the bundle's Patient |
| Task | encounter.reference | the bundle's Encounter |
<!-- fhir-checked:end -->

Extensions use `https://carebridge.example/fhir/StructureDefinition/<name>` (`age-band`,
`follow-up-due`, `task-audience`); any other extension URL is `unsupported_extension`. Text is
stripped and must not contain control characters, invisible format characters (bidi overrides,
zero-width characters) or line/paragraph separators; only task instructions may contain `\n`.
Dates are plain `YYYY-MM-DD` — date-times and partial dates are `invalid_value`. Encounter
`period.start` is optional and only checked to be on or before `period.end`.

Task kind codes are the CareBridge codes (`follow_up_appointment`, `medication_review`,
`education`, `home_care`, `equipment`, `other`), with system
`https://carebridge.example/fhir/CodeSystem/task-kind`, matched exactly (lower case). No real terminology (SNOMED CT, LOINC) is mapped.

### Task status

<!-- fhir-task-status:start -->
| FHIR Task.status | CareBridge status |
|---|---|
| requested | todo |
| accepted | todo |
| in-progress | in_progress |
| completed | done |
| cancelled | cancelled |
<!-- fhir-task-status:end -->

`draft`, `received`, `ready`, `rejected`, `on-hold`, `failed` and `entered-in-error` are
`unsupported_value`. Imported tasks are never published by an import: they enter the plan like any
coordinator-created task and still need a reviewer's publication before a patient sees them.

## Intentionally unsupported resources

<!-- fhir-unsupported:start -->
| Resource | Why not |
|---|---|
| CarePlan | plans are built and published by reviewers in CareBridge |
| Condition | CareBridge stores no diagnoses |
| DocumentReference | notes are uploaded as synthetic text files, never imported |
| MedicationRequest | medication tasks are coordination reminders, not orders |
| Observation | CareBridge stores no clinical measurements |
| Organization | care units are configured in CareBridge |
| Practitioner | staff accounts come from CareBridge identity, not imports |
<!-- fhir-unsupported:end -->

Every other resource type is refused the same way (`unsupported_resource`).

## Provenance

A mapping lists, for every value it produced, the CareBridge field, the source resource type,
its `fullUrl`, its synthetic identifier and the JSON pointer of the value inside the bundle, e.g.

```json
{ "target": "task[0].dueDate", "resourceType": "Task",
  "fullUrl": "urn:uuid:9e3d1c74-5f60-4182-8c93-2d4e5f607182",
  "identifier": "DEMO-TASK-2101", "pointer": "/entry/2/resource/restriction/period/end" }
```

The import will store these next to the created records, so every imported value can be traced back
to the exact element it came from.

## Refusals

A bundle maps completely or not at all. All problems are collected and returned sorted by path,
each as a stable code plus a JSON pointer — never the refused value, so refusals are safe to log
and to show.

<!-- fhir-issues:start -->
| Code | Meaning |
|---|---|
| unsupported_fhir_version | the declared version is not 4.0 or 4.0.1 |
| not_a_bundle | the body is not a Bundle |
| not_synthetic | the HTEST security label is missing |
| empty_bundle | no entries |
| too_many_entries | more than 50 entries |
| too_many_tasks | more than 20 Tasks |
| invalid_full_url | fullUrl missing or not urn:uuid |
| duplicate_full_url | two entries share a fullUrl |
| unsupported_resource | a resource type outside Patient, Encounter, Task |
| patient_count | not exactly one Patient |
| encounter_count | not exactly one Encounter |
| field_not_allowed | a field outside the allowed list |
| missing_identifier | no identifier with the synthetic system |
| invalid_identifier | more than one identifier, or a value in the wrong format |
| duplicate_identifier | two Tasks share an identifier |
| missing_value | a required element is absent |
| invalid_value | an element breaks its rule (length, characters, date, range) |
| unsupported_value | a code or status outside the supported list |
| unsupported_extension | an extension URL CareBridge does not read |
| unresolved_reference | a reference that is not a fullUrl in the bundle |
| wrong_reference_target | a reference to the wrong resource type |
<!-- fhir-issues:end -->

The test sample is `apps/api/src/test/resources/fhir/synthetic-discharge-bundle.json`.
