package com.dazzle.asklepios.integration.story;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one encounter export into the chart folder format the SOMALUS AI service (PatientStoryAgent) already loads
 * with its {@code load_chart()}: a {@code manifest.json} with {@code patientNumber} and {@code files[]}
 * ({@code filename, documentType, documentId, recordedAt, title}), and one JSON document per file with the keys
 * {@code patientNumber, documentId, documentType, title, recordedAt, author, encounter, narrative, facts}.
 *
 * <pre>
 * {root}/{ASKPATID}/manifest.json                         the chart the AI service loads: the encounter delivered last
 * {root}/{ASKPATID}/encounters/{visit}/manifest.json      the same chart, kept per encounter (history)
 * {root}/{ASKPATID}/encounters/{visit}/{section}.json     the documents of that encounter
 * </pre>
 *
 * The AI service takes the first document of each type it finds, so one manifest describes exactly one encounter:
 * visits are never mixed. Nothing is made up: a value the export does not hold is left out, and every record the AI
 * format has no field for is kept word for word in {@code facts.sourceRecords} / {@code facts.unmappedSections}.
 * Only the JDK is used here, so the mapping can be checked without the application.
 */
final class StoryChart {

    static final String ENCOUNTERS_DIR = "encounters";
    static final String MANIFEST = "manifest.json";
    private static final Pattern MANIFEST_FILENAME = Pattern.compile("\"filename\"\\s*:\\s*\"([^\"]*)\"");

    /** The manifest in the patient folder was not written by the Story (an existing chart): it is never replaced. */
    static final class Conflict extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Conflict(String message) {
            super(message);
        }
    }

    /** The documents of one encounter, keyed by their file name relative to the patient folder. */
    static final class Chart {
        final String visit;
        final Map<String, Map<String, Object>> documents;
        final Map<String, Object> manifest;
        final List<String> unmappedSections;

        Chart(String visit, Map<String, Map<String, Object>> documents, Map<String, Object> manifest,
                List<String> unmappedSections) {
            this.visit = visit;
            this.documents = documents;
            this.manifest = manifest;
            this.unmappedSections = unmappedSections;
        }
    }

    private StoryChart() {
    }

    // ------------------------------------------------------------------------------------------------ mapping

    /**
     * @param export        the ENCOUNTER_CLOSED message as plain maps and lists
     * @param patientNumber the patient folder name, i.e. the ASKLEPIOS patient id (never the display number)
     * @param visit         the safe visit name used in file names
     */
    static Chart build(Map<String, Object> export, String patientNumber, String visit) {
        Map<String, Object> patient = map(export.get("patient"));
        Map<String, Object> encounter = map(export.get("encounter"));
        Map<String, Object> clinical = map(export.get("clinical"));
        Map<String, Object> history = map(export.get("patientHistory"));

        String encDate = firstNonNull(date(encounter.get("encounterDate")), date(encounter.get("createdDate")));
        Map<String, Object> practitioner = map(encounter.get("practitioner"));
        String departmentName = str(encounter.get("departmentName"));
        Map<String, Object> author = null;
        if (!practitioner.isEmpty()) {
            author = new LinkedHashMap<>();
            put(author, "name", str(practitioner.get("name")));
            put(author, "specialty", str(practitioner.get("specialty")));
            put(author, "department", departmentName);
            put(author, "userId", str(practitioner.get("id")));
        }
        String encounterNumber = firstNonNull(str(encounter.get("encounterNumber")), visit);
        Map<String, Object> encRef = new LinkedHashMap<>();
        encRef.put("id", encounterNumber);
        encRef.put("number", encounterNumber);
        put(encRef, "type", str(encounter.get("encounterType")));
        put(encRef, "status", firstNonNull(str(encounter.get("encounterStatus")), str(encounter.get("status"))));
        put(encRef, "department", departmentName);
        put(encRef, "practitioner", practitioner.isEmpty() ? null : str(practitioner.get("name")));
        put(encRef, "reason", str(encounter.get("encounterReason")));

        Builder b = new Builder(patientNumber, visit, encDate, author, encRef);

        // demographics: the display number is the MRN, the ASKLEPIOS id stays the patient id
        Map<String, Object> demo = new LinkedHashMap<>();
        Map<String, Object> demoPatient = new LinkedHashMap<>();
        put(demoPatient, "id", str(patient.get("id")));
        put(demoPatient, "mrn", str(patient.get("mrn")));
        put(demoPatient, "firstName", str(patient.get("firstName")));
        String middle = join(" ", str(patient.get("secondName")), str(patient.get("thirdName")));
        put(demoPatient, "middleName", middle);
        put(demoPatient, "lastName", str(patient.get("lastName")));
        put(demoPatient, "name", join(" ", str(patient.get("firstName")), str(patient.get("secondName")),
                str(patient.get("thirdName")), str(patient.get("lastName"))));
        put(demoPatient, "dob", str(patient.get("dateOfBirth")));
        String gender = str(patient.get("gender"));
        put(demoPatient, "sex", gender == null ? null : gender.toLowerCase());
        demo.put("patient", demoPatient);
        demo.put("patientRecord", patient);
        b.add("demographics", "demographics", "Patient demographics", encDate, null, demo);

        Set<String> mapped = new LinkedHashSet<>();

        // vitals: vital signs and body measurements, one set each
        List<Object> vitalRows = list(clinical.get("vitalSigns"));
        List<Object> bodyRows = list(clinical.get("bodyMeasurements"));
        if (!vitalRows.isEmpty() || !bodyRows.isEmpty()) {
            mapped.add("vitalSigns");
            mapped.add("bodyMeasurements");
            List<Object> sets = new ArrayList<>();
            List<Object> source = new ArrayList<>();
            for (Object o : vitalRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("id", "VIT-" + str(r.get("id")));
                s.put("date", firstNonNull(date(r.get("createdDate")), encDate));
                Number sys = num(r.get("bloodPressureSystolic"));
                Number dia = num(r.get("bloodPressureDiastolic"));
                if (sys != null && dia != null) {
                    Map<String, Object> bp = new LinkedHashMap<>();
                    bp.put("systolic", sys);
                    bp.put("diastolic", dia);
                    bp.put("unit", "mmHg");
                    bp.put("text", plain(sys) + "/" + plain(dia) + " mmHg");
                    s.put("bloodPressure", bp);
                }
                reading(s, "heartRate", num(r.get("heartRate")), "bpm");
                reading(s, "temperature", num(r.get("temperature")), null);
                reading(s, "oxygenSaturation", num(r.get("oxygenSaturation")), "%");
                reading(s, "respiratoryRate", num(r.get("respiratoryRate")), "/min");
                sets.add(s);
                source.add(r);
            }
            for (Object o : bodyRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("id", "BM-" + str(r.get("id")));
                s.put("date", firstNonNull(date(r.get("createdDate")), encDate));
                reading(s, "weight", num(r.get("weight")), null);
                reading(s, "height", num(r.get("height")), null);
                sets.add(s);
                source.add(r);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("sets", sets);
            facts.put("sourceRecords", source);
            b.add("vitals", "vitals", "Vital signs", encDate, null, facts);
        }

        // allergies
        List<Object> allergyRows = list(clinical.get("allergies"));
        if (!allergyRows.isEmpty()) {
            mapped.add("allergies");
            List<Object> items = new ArrayList<>();
            for (Object o : allergyRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("id", "ALG-" + str(r.get("id")));
                put(a, "substance", firstNonNull(str(r.get("allergenName")),
                        "Allergen (catalog id " + str(r.get("allergenId")) + ")"));
                put(a, "reaction", str(r.get("allergicReactions")));
                put(a, "severity", str(r.get("severity")));
                put(a, "status", str(r.get("status")));
                put(a, "onsetDate", date(r.get("onsetDate")));
                put(a, "recordedDate", date(r.get("createdDate")));
                items.add(a);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("allergies", items);
            facts.put("sourceRecords", allergyRows);
            b.add("allergies", "allergy", "Allergy list", encDate, null, facts);
        }

        // diagnoses of the visit (the export holds the catalog id only) and the patient's problem list
        List<Object> dxRows = list(clinical.get("diagnoses"));
        List<Object> problemRows = list(history.get("problems"));
        if (!dxRows.isEmpty() || !problemRows.isEmpty()) {
            mapped.add("diagnoses");
            mapped.add("patientHistory.problems");
            List<Object> conditions = new ArrayList<>();
            List<Object> source = new ArrayList<>();
            for (Object o : dxRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("id", "DX-" + str(r.get("id")));
                put(c, "display", "Diagnosis (catalog id " + str(r.get("diagnosisId")) + ")");
                put(c, "status", str(r.get("type")));
                put(c, "recordedDate", firstNonNull(date(r.get("createdDate")), encDate));
                conditions.add(c);
                source.add(r);
            }
            for (Object o : problemRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("id", "PROB-" + str(r.get("id")));
                put(c, "display", firstNonNull(str(r.get("condition")), str(r.get("freeText"))));
                put(c, "status", firstNonNull(str(r.get("conditionStatus")), str(r.get("status"))));
                put(c, "onsetDate", date(r.get("dateOfDiagnosis")));
                put(c, "recordedDate", date(r.get("createdDate")));
                conditions.add(c);
                source.add(r);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("conditions", conditions);
            facts.put("sourceRecords", source);
            b.add("diagnoses", "diagnosis", "Problem list", encDate, null, facts);
        }

        // medications: the visit's prescriptions
        List<Object> rxRows = list(clinical.get("prescriptions"));
        List<Object> meds = new ArrayList<>();
        for (Object o : rxRows) {
            Map<String, Object> rx = map(o);
            for (Object mo : list(rx.get("medications"))) {
                Map<String, Object> m = map(mo);
                Map<String, Object> med = new LinkedHashMap<>();
                med.put("id", "MED-" + str(m.get("id")));
                put(med, "name", firstNonNull(str(m.get("otherMedicationName")),
                        "Medication (catalog id " + firstNonNull(str(m.get("medicationsId")),
                                str(m.get("pharmaceuticalId"))) + ")"));
                put(med, "dose", join(" ", plainOrNull(m.get("dose")), str(m.get("doesUnit"))));
                put(med, "route", str(m.get("rout")));
                put(med, "frequency", str(m.get("frequency")));
                put(med, "status", firstNonNull(str(m.get("status")), str(rx.get("status"))));
                put(med, "startDate", date(rx.get("prescriptionDate")));
                meds.add(med);
            }
        }
        if (!rxRows.isEmpty()) {
            mapped.add("prescriptions");
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("medications", meds);
            facts.put("sourceRecords", rxRows);
            b.add("medications", "medication", "Medication list", encDate, null, facts);
        }

        // immunizations
        List<Object> vaxRows = list(clinical.get("vaccinations"));
        if (!vaxRows.isEmpty()) {
            mapped.add("vaccinations");
            List<Object> items = new ArrayList<>();
            for (Object o : vaxRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("id", "IMM-" + str(r.get("id")));
                put(v, "vaccine", "Vaccine (catalog id " + str(r.get("vaccineId")) + ")");
                put(v, "lot", str(r.get("vaccineLotNumber")));
                put(v, "date", date(r.get("dateAdministered")));
                put(v, "site", str(r.get("administeredLocation")));
                items.add(v);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("immunizations", items);
            facts.put("sourceRecords", vaxRows);
            b.add("immunizations", "immunization", "Immunizations", encDate, null, facts);
        }

        // clinical note: the visit's progress notes (cancelled ones are kept in sourceRecords only)
        List<Object> noteRows = list(clinical.get("progressNotes"));
        if (!noteRows.isEmpty()) {
            mapped.add("progressNotes");
            StringBuilder text = new StringBuilder();
            for (Object o : noteRows) {
                Map<String, Object> r = map(o);
                String t = str(r.get("noteText"));
                if (t == null || r.get("cancelledDate") != null) {
                    continue;
                }
                if (text.length() > 0) {
                    text.append("\n");
                }
                String d = date(r.get("createdDate"));
                text.append(d == null ? "" : "[" + d + "] ").append(t);
            }
            Map<String, Object> note = new LinkedHashMap<>();
            note.put("id", "NOTE-" + visit);
            note.put("title", "Progress notes");
            note.put("date", encDate);
            note.put("text", text.toString());
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("note", note);
            facts.put("sourceRecords", noteRows);
            b.add("clinical-note", "clinical-note", "Progress notes", encDate, text.length() == 0 ? null
                    : text.toString(), facts);
        }

        // care plan: the visit's plans
        List<Object> planRows = list(clinical.get("plans"));
        if (!planRows.isEmpty()) {
            mapped.add("plans");
            List<Object> items = new ArrayList<>();
            for (Object o : planRows) {
                Map<String, Object> r = map(o);
                addPlanItem(items, "PLANG-" + str(r.get("id")), "Goals", str(r.get("goals")), encDate);
                addPlanItem(items, "PLANT-" + str(r.get("id")), "Treatment plan", str(r.get("treatmentPlan")), encDate);
            }
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("items", items);
            facts.put("sourceRecords", planRows);
            b.add("care-plan", "care-plan", "Care plan", encDate, null, facts);
        }

        // dental: tooth findings the chart actually records, and the planned treatments
        List<Object> chartRows = list(clinical.get("dentalCharts"));
        List<Object> dplanRows = list(clinical.get("dentalTreatmentPlans"));
        List<Object> dplannedRows = list(clinical.get("dentalPlannedTreatments"));
        if (!chartRows.isEmpty() || !dplanRows.isEmpty() || !dplannedRows.isEmpty()) {
            mapped.add("dentalCharts");
            mapped.add("dentalTreatmentPlans");
            mapped.add("dentalPlannedTreatments");
            List<Object> findings = new ArrayList<>();
            for (Object o : chartRows) {
                Map<String, Object> chart = map(o);
                for (Object to : list(chart.get("teeth"))) {
                    Map<String, Object> t = map(to);
                    String status = str(t.get("inventoryStatus"));
                    boolean missing = Boolean.TRUE.equals(t.get("missing"));
                    if (!missing && (status == null || "ACTIVE".equals(status))) {
                        continue;   // a tooth with nothing recorded is not a finding
                    }
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("id", "DEN-" + str(t.get("id")));
                    put(f, "tooth", str(t.get("toothNumber")));
                    put(f, "finding", missing ? "Missing" : status);
                    put(f, "chartType", str(chart.get("chartType")));
                    put(f, "numberingSystem", str(chart.get("numberingSystem")));
                    put(f, "date", firstNonNull(date(chart.get("chartDate")), encDate));
                    findings.add(f);
                }
            }
            List<Object> planned = new ArrayList<>();
            for (Object o : dplanRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("id", "DTP-" + str(r.get("id")));
                put(p, "treatment", firstNonNull(str(r.get("title")), str(r.get("planNumber"))));
                put(p, "status", str(r.get("status")));
                put(p, "date", firstNonNull(date(r.get("createdDate")), encDate));
                planned.add(p);
            }
            for (Object o : dplannedRows) {
                Map<String, Object> r = map(o);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("id", "DPT-" + str(r.get("id")));
                put(p, "treatment", firstNonNull(str(r.get("clinicalDetails")), str(r.get("note")),
                        "Planned dental treatment"));
                put(p, "status", str(r.get("status")));
                put(p, "date", firstNonNull(date(r.get("createdDate")), encDate));
                planned.add(p);
            }
            List<Object> source = new ArrayList<>();
            source.addAll(chartRows);
            source.addAll(dplanRows);
            source.addAll(dplannedRows);
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("findings", findings);
            facts.put("plannedTreatments", planned);
            facts.put("sourceRecords", source);
            b.add("dental", "dental", "Dental record", encDate, null, facts);
        }

        // everything no AI field exists for stays in the visit document, word for word
        Map<String, Object> unmapped = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : clinical.entrySet()) {
            if (!mapped.contains(e.getKey()) && !list(e.getValue()).isEmpty()) {
                unmapped.put(e.getKey(), e.getValue());
            }
        }
        for (Map.Entry<String, Object> e : history.entrySet()) {
            if (!mapped.contains("patientHistory." + e.getKey()) && !list(e.getValue()).isEmpty()) {
                unmapped.put("patientHistory." + e.getKey(), e.getValue());
            }
        }

        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", "VIS-" + visit);
        v.put("encounterId", encounterNumber);
        v.put("encounterNumber", encounterNumber);
        v.put("date", encDate);
        put(v, "title", str(encounter.get("encounterReason")) == null ? "Encounter " + encounterNumber
                : "Encounter " + encounterNumber + ": " + str(encounter.get("encounterReason")));
        put(v, "reason", str(encounter.get("encounterReason")));
        put(v, "department", departmentName);
        put(v, "practitioner", practitioner.isEmpty() ? null : str(practitioner.get("name")));
        put(v, "type", str(encounter.get("encounterType")));
        put(v, "status", firstNonNull(str(encounter.get("encounterStatus")), str(encounter.get("status"))));
        Map<String, Object> visitFacts = new LinkedHashMap<>();
        visitFacts.put("visit", v);
        visitFacts.put("encounterRecord", encounter);
        visitFacts.put("unmappedSections", unmapped);
        b.add("visit", "visit", "Encounter " + encounterNumber, encDate, null, visitFacts);

        return b.finish(new ArrayList<>(unmapped.keySet()));
    }

    private static void addPlanItem(List<Object> items, String id, String title, String text, String date) {
        if (text == null) {
            return;
        }
        Map<String, Object> i = new LinkedHashMap<>();
        i.put("id", id);
        i.put("title", title);
        i.put("text", text);
        i.put("date", date);
        i.put("status", "Planned");
        items.add(i);
    }

    private static void reading(Map<String, Object> set, String key, Number value, String unit) {
        if (value == null) {
            return;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("value", value);
        if (unit != null) {
            r.put("unit", unit);   // a unit the export does not state is not added; the AI service uses its default
        }
        r.put("text", unit == null ? plain(value) : plain(value) + " " + unit);
        set.put(key, r);
    }

    /** Collects the documents in a fixed order and builds the manifest from them. */
    private static final class Builder {
        private final String patientNumber;
        private final String visit;
        private final String encDate;
        private final Map<String, Object> author;
        private final Map<String, Object> encounter;
        private final Map<String, Map<String, Object>> documents = new LinkedHashMap<>();
        private final List<Object> files = new ArrayList<>();

        Builder(String patientNumber, String visit, String encDate, Map<String, Object> author,
                Map<String, Object> encounter) {
            this.patientNumber = patientNumber;
            this.visit = visit;
            this.encDate = encDate;
            this.author = author;
            this.encounter = encounter;
        }

        void add(String name, String type, String title, String recordedAt, String narrative,
                Map<String, Object> facts) {
            String documentId = "DOC-" + type.toUpperCase().replace('-', '_') + "-" + visit;
            String filename = ENCOUNTERS_DIR + "/" + visit + "/" + name + ".json";
            String recorded = firstNonNull(recordedAt, encDate);
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("patientNumber", patientNumber);
            doc.put("documentId", documentId);
            doc.put("documentType", type);
            doc.put("title", title);
            put(doc, "recordedAt", recorded);
            doc.put("author", author);
            doc.put("encounter", encounter);
            put(doc, "narrative", narrative);
            doc.put("facts", facts);
            documents.put(filename, doc);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("filename", filename);
            entry.put("documentType", type);
            entry.put("documentId", documentId);
            put(entry, "recordedAt", recorded);
            entry.put("title", title);
            files.add(entry);
        }

        Chart finish(List<String> unmappedSections) {
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("patientNumber", patientNumber);
            manifest.put("files", files);
            return new Chart(visit, documents, manifest, unmappedSections);
        }
    }

    // ------------------------------------------------------------------------------------------------ storage

    /**
     * Writes the chart into the patient folder: the encounter's documents and manifest first, the patient's
     * {@code manifest.json} last (so a reader never sees a manifest whose files are not there yet). Every file is
     * written to a hidden temp file and moved into place, then read back. Writing the same encounter again gives the
     * same bytes. Other encounters, the saved export files and any existing chart are not touched.
     *
     * @throws Conflict when the patient folder already holds a chart the Story did not write
     */
    static void write(Path patientDir, Chart chart, Function<Object, byte[]> json) throws IOException {
        Path rootManifest = patientDir.resolve(MANIFEST);
        if (Files.exists(rootManifest)) {
            if (!isOurs(new String(Files.readAllBytes(rootManifest), StandardCharsets.UTF_8))) {
                throw new Conflict("The patient folder already holds a chart that was not written by the Story; "
                        + "it was not overwritten.");
            }
        }
        Path dir = patientDir.resolve(ENCOUNTERS_DIR).resolve(chart.visit).normalize();
        if (!patientDir.equals(dir.getParent().getParent())) {
            throw new IOException("invalid encounter folder");
        }
        Files.createDirectories(dir);
        for (Map.Entry<String, Map<String, Object>> e : chart.documents.entrySet()) {
            Path file = patientDir.resolve(e.getKey()).normalize();
            if (!dir.equals(file.getParent())) {
                throw new IOException("invalid document location");
            }
            atomicWrite(file, json.apply(e.getValue()));
        }
        byte[] manifest = json.apply(chart.manifest);
        atomicWrite(dir.resolve(MANIFEST), manifest);
        atomicWrite(rootManifest, manifest);
    }

    /** A manifest the Story wrote lists only files under {@code encounters/}; any other chart does not. */
    static boolean isOurs(String manifestText) {
        Matcher m = MANIFEST_FILENAME.matcher(manifestText);
        boolean any = false;
        while (m.find()) {
            any = true;
            if (!m.group(1).startsWith(ENCOUNTERS_DIR + "/")) {
                return false;
            }
        }
        return any;
    }

    private static void atomicWrite(Path file, byte[] content) throws IOException {
        Path tmp = file.resolveSibling("." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(tmp, content, StandardOpenOption.CREATE_NEW);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        if (!Arrays.equals(content, Files.readAllBytes(file))) {
            throw new IOException("saved file does not match: " + file.getFileName());
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : Collections.emptyList();
    }

    private static String str(Object o) {
        if (o == null) {
            return null;
        }
        String s = o instanceof Number ? plain((Number) o) : o.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static Number num(Object o) {
        if (o instanceof Number) {
            return (Number) o;
        }
        String s = str(o);
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String plain(Number n) {
        BigDecimal d = n instanceof BigDecimal ? (BigDecimal) n : new BigDecimal(n.toString());
        return d.stripTrailingZeros().toPlainString();
    }

    private static String plainOrNull(Object o) {
        Number n = num(o);
        return n == null ? null : plain(n);
    }

    /** yyyy-MM-dd from a date or an ISO timestamp; null when it is not one. */
    private static String date(Object o) {
        String s = str(o);
        return s != null && s.length() >= 10 && s.substring(0, 10).matches("\\d{4}-\\d{2}-\\d{2}")
                ? s.substring(0, 10) : null;
    }

    private static String join(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(sep);
                }
                sb.append(p);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }
}
