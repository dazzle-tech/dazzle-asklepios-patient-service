package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.Appointment;
import com.dazzle.asklepios.domain.BodyMeasurements;
import com.dazzle.asklepios.domain.ExternalLabResult;
import com.dazzle.asklepios.domain.ExternalRadiologyReport;
import com.dazzle.asklepios.domain.CurrentMedication;
import com.dazzle.asklepios.domain.FamilyHistory;
import com.dazzle.asklepios.domain.Hospitalization;
import com.dazzle.asklepios.domain.PatientAllergies;
import com.dazzle.asklepios.domain.PatientProblem;
import com.dazzle.asklepios.domain.SocialHistory;
import com.dazzle.asklepios.domain.SurgicalHistory;
import com.dazzle.asklepios.domain.UrgentCareMedicationOrder;
import com.dazzle.asklepios.domain.PatientPrescription;
import com.dazzle.asklepios.domain.PatientPrescriptionMedication;
import com.dazzle.asklepios.domain.ProgressNote;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.VitalSigns;
import com.dazzle.asklepios.domain.enumeration.AppointmentStatus;
import com.dazzle.asklepios.domain.enumeration.BookingMode;
import com.dazzle.asklepios.domain.enumeration.DiagnosisType;
import com.dazzle.asklepios.domain.enumeration.DischargeType;
import com.dazzle.asklepios.domain.enumeration.EncounterBillingStatus;
import com.dazzle.asklepios.domain.enumeration.EncounterPriority;
import com.dazzle.asklepios.domain.enumeration.EncounterReason;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.TemplateType;
import com.dazzle.asklepios.domain.enumeration.AllergenTypes;
import com.dazzle.asklepios.domain.enumeration.PatientAllergyStatus;
import com.dazzle.asklepios.domain.enumeration.PatientHistoryStatus;
import com.dazzle.asklepios.domain.enumeration.PrescriptionInstructionsType;
import com.dazzle.asklepios.domain.enumeration.PrescriptionStatus;
import com.dazzle.asklepios.domain.enumeration.MedFrequency;
import com.dazzle.asklepios.domain.enumeration.MedicationInstructionType;
import com.dazzle.asklepios.domain.enumeration.MedicationOrderStatus;
import com.dazzle.asklepios.domain.enumeration.diagnostictest.TestResultMarker;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns a visit received from the partner hospital system into a closed Ask visit, so it shows in the patient's
 * visits like any other:
 * <ul>
 *   <li>a past appointment (COMPLETED) from the partner's start and end time, on the department;</li>
 *   <li>the visit itself, closed (COMPLETED, or DISCHARGED for emergency), financially closed, marked
 *       {@code source = PARTNER} with the partner's visit id;</li>
 *   <li>its vital signs and its diagnoses whose ICD code Ask has.</li>
 * </ul>
 * Everything is written directly, not through the appointment and visit services: no availability check, no
 * billing, no default service, no tasks, and the visit is never sent back to the partner. The same partner visit
 * received again updates the same Ask visit and replaces its vital signs and diagnoses.
 */
@Service
public class PartnerVisitImporter {

    private static final Logger LOG = LoggerFactory.getLogger(PartnerVisitImporter.class);
    public static final String SOURCE = "PARTNER";
    static final String BY = "partner";
    static final Duration DEFAULT_LENGTH = Duration.ofMinutes(30);

    private final EntityManager em;
    private final PartnerProperties properties;
    private final ObjectMapper objectMapper;

    public PartnerVisitImporter(EntityManager em, PartnerProperties properties, ObjectMapper objectMapper) {
        this.em = em;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** What was made: the Ask visit, and what of the partner's visit could not be taken (empty = everything). */
    public record Imported(Long encounterId, String encounterNumber, List<String> skipped) {}

    /** Creates or updates the Ask visit of one partner visit. Throws when it cannot be made (nothing is kept then). */
    @Transactional
    public Imported importVisit(String partnerEncounterId, Long patientId, String payload) throws Exception {
        if (patientId == null) {
            throw new IllegalStateException("the patient is not known in Ask");
        }
        JsonNode visit = objectMapper.readTree(payload);
        JsonNode e = visit.path("encounter");
        List<String> skipped = new ArrayList<>();

        Long departmentId = department(text(e, "DEPARTMENT"));
        if (departmentId == null) {
            throw new IllegalStateException("department '" + text(e, "DEPARTMENT") + "' is not mapped and no default is set");
        }
        Long facilityId = properties.getDefaultFacilityId();
        EncounterType type = type(text(e, "ENCOUNTER_TYPE"));
        Instant start = firstNonNull(time(text(e, "ENCOUNTER_START_TIME")), time(text(e, "ENCOUNTER_DATE_TIME")));
        if (start == null) {
            throw new IllegalStateException("the visit has no start time (ENCOUNTER_START_TIME / ENCOUNTER_DATE_TIME)");
        }
        Instant end = time(text(e, "ENCOUNTER_END_TIME"));
        Instant appointmentEnd = end != null && end.isAfter(start) ? end : start.plus(DEFAULT_LENGTH);
        EncounterPriority priority = urgent(e) ? EncounterPriority.URGENT : EncounterPriority.NORMAL;
        Patient patient = em.getReference(Patient.class, patientId);
        ZoneId zone = ZoneId.of(properties.getInboundTimeZone());

        PatientEncounter encounter = em.createQuery(
                        "select e from PatientEncounter e where e.partnerEncounterId = :id", PatientEncounter.class)
                .setParameter("id", partnerEncounterId).getResultStream().findFirst().orElse(null);
        Appointment appointment = encounter == null ? new Appointment() : encounter.getAppointment();

        appointment.setFacilityId(facilityId);
        appointment.setDepartmentId(departmentId);
        appointment.setResourceType(TemplateType.DEPARTMENT);
        appointment.setResourceId(departmentId);
        appointment.setStartDatetime(start);
        appointment.setEndDatetime(appointmentEnd);
        appointment.setPatient(patient);
        appointment.setRequirePractitioner(false);
        appointment.setService(type == EncounterType.EMERGENCY ? EncounterReason.URGENT_VISIT : EncounterReason.CONSULTATION);
        appointment.setBookingMode(BookingMode.QUICK);
        appointment.setStatus(AppointmentStatus.COMPLETED);
        appointment.setDeferred(false);
        appointment.setRequireConfirmation(false);
        appointment.setPriority(priority);
        appointment.setOriginType(SOURCE);
        appointment.setOriginName(partnerEncounterId);
        appointment.setNote("Visit at the partner hospital (" + nonNull(text(e, "FACILITY")) + ")");
        appointment.setCheckedInAt(start);
        if (appointment.getId() == null) {
            em.persist(appointment);
        }

        boolean created = encounter == null;
        if (created) {
            encounter = new PatientEncounter();
            encounter.setPatient(patient);
            encounter.setAppointment(appointment);
            encounter.setSource(SOURCE);
            encounter.setPartnerEncounterId(partnerEncounterId);
            LocalDateTime local = LocalDateTime.ofInstant(start, zone);
            encounter.setEncounterDate(local.toLocalDate());
            encounter.setEncounterTime(local.toLocalTime());
        }
        encounter.setFacilityId(facilityId);
        encounter.setDepartmentId(departmentId);
        encounter.setEncounterType(type);
        encounter.setEncounterReason(appointment.getService());
        encounter.setPriorityLevel(priority);
        boolean emergency = type == EncounterType.EMERGENCY;
        encounter.setStatus(emergency ? TreatmentStatus.DISCHARGED : TreatmentStatus.COMPLETED);
        if (emergency) {
            // a discharged visit needs both (database check); the partner sends no discharge type yet
            encounter.setDischargeType(DischargeType.DISCHARGED_TO_HOME);
            encounter.setDischargeAt(LocalDateTime.ofInstant(appointmentEnd, zone));
        }
        encounter.setChiefComplaint(clean(text(e, "CHIEF_COMPLAINT")));
        encounter.setHistoryOfPresentIllness(clean(text(e, "HISTORY_OF_PRESENT_ILLNESS")));
        encounter.setPhysicalExaminationSummery(firstNonNull(clean(text(e, "PHYSICAL_EXAMINATION")),
                clean(text(e, "EXAM_ON_ADMISSION"))));
        encounter.setNotes(notes(e));
        encounter.setStartedBy(BY);
        encounter.setStartedDate(start);
        encounter.setCompletedBy(BY);
        encounter.setCompletedAt(appointmentEnd);
        encounter.setBillingStatus(EncounterBillingStatus.FINANCIALLY_CLOSED);
        encounter.setFinanciallyClosedAt(Instant.now());
        encounter.setFinanciallyClosedBy(BY);
        if (created) {
            em.persist(encounter);
        }
        em.flush();
        Long encounterId = encounter.getId();
        if (created) {
            withdrawHl7Event(encounterId);
        }

        // received again: vital signs are updated in place (their audit log keeps them, so they are never deleted);
        // diagnoses are replaced
        em.createQuery("delete from PatientDiagnosis d where d.encounterId = :id").setParameter("id", encounterId).executeUpdate();
        vitals(visit.path("vital_signs"), patient, encounterId, skipped);
        Long primaryIcd = diagnoses(visit.path("diagnoses"), patient, encounterId, skipped);
        bodyMeasurements(visit, patient, encounterId);
        allergies(visit.path("allergies"), patientId, encounterId);
        results(visit.path("results"), patientId, encounterId, skipped);
        clinicalNotes(visit.path("clinical_notes"), patient, encounter);
        prescriptions(visit.path("prescriptions"), patient, encounter, primaryIcd, skipped);
        history(visit.path("past_medical_history"), patient, skipped);
        medicationOrders(visit.path("medication_orders"), patient, encounter, skipped);
        em.flush();

        String number = (String) em.createNativeQuery("select encounter_number from patient_encounters where id = :id")
                .setParameter("id", encounterId).getSingleResult();
        LOG.info("[PARTNER-IN] partner visit {} {} as Ask visit {} ({}); not taken: {}", partnerEncounterId,
                created ? "added" : "updated", encounterId, number, skipped);
        return new Imported(encounterId, number, skipped);
    }

    /**
     * A new visit makes a PATIENT_VISIT_CREATED HL7 event (database trigger). The partner's own visit must not go
     * out to HL7 systems, so the event is withdrawn before it is committed (where the HL7 schema exists).
     */
    private void withdrawHl7Event(Long encounterId) {
        Object table = em.createNativeQuery("select to_regclass('\"HL7_INTEGRATION\".hl7_event')::text").getSingleResult();
        if (table != null) {
            em.createNativeQuery("delete from \"HL7_INTEGRATION\".hl7_event where object_key = :id "
                            + "and event_type = 'PATIENT_VISIT_CREATED'")
                    .setParameter("id", String.valueOf(encounterId)).executeUpdate();
        }
    }

    private static Integer orZero(Integer n) {
        return n == null ? 0 : n;
    }

    // ---- parts of the visit ------------------------------------------------------------------------

    private void vitals(JsonNode list, Patient patient, Long encounterId, List<String> skipped) {
        // the visit's current readings, reused in order; those left over are switched off, not deleted
        List<VitalSigns> existing = new ArrayList<>(em.createQuery(
                        "select v from VitalSigns v where v.encounterId = :id and v.isActive = true order by v.id",
                        VitalSigns.class)
                .setParameter("id", encounterId).getResultList());
        int reused = 0;
        int i = 0;
        for (JsonNode v : iterable(list)) {
            i++;
            Integer systolic = positiveInt(v.get("BP_SYSTOLIC"));
            Integer diastolic = positiveInt(v.get("BP_DIASTOLIC"));
            BigDecimal temperature = positive(v.get("TEMPERATURE"));
            if (systolic == null || diastolic == null || temperature == null) {
                // Ask needs blood pressure and temperature in a vital signs record
                skipped.add("vital_signs[" + i + "]: no blood pressure or temperature");
                continue;
            }
            VitalSigns row = reused < existing.size() ? existing.get(reused++) : new VitalSigns();
            row.setPatient(patient);
            row.setEncounterId(encounterId);
            row.setBloodPressureSystolic(systolic);
            row.setBloodPressureDiastolic(diastolic);
            row.setTemperature(temperature);
            // required columns in Ask: 0 = not measured, as Ask's own screens save it
            row.setHeartRate(orZero(positiveInt(v.get("PULSE"))));
            row.setRespiratoryRate(orZero(positiveInt(v.get("RESPIRATORY_RATE"))));
            BigDecimal spo2 = positive(v.get("SPO2"));
            row.setOxygenSaturation(spo2 == null ? BigDecimal.ZERO : spo2);
            row.setIsTriage(false);
            row.setIsActive(true);
            row.setNotes(clean("From the partner hospital" + suffix(" at ", text(v, "READ_DATE"))
                    + suffix(", by ", text(v, "RECORDED_BY"))));
            if (row.getId() == null) {
                em.persist(row);
            }
        }
        for (VitalSigns left : existing.subList(reused, existing.size())) {
            left.setIsActive(false);   // no longer in the partner's visit
        }
    }

    /** Returns the primary diagnosis' ICD id (null when none was taken). */
    private Long diagnoses(JsonNode list, Patient patient, Long encounterId, List<String> skipped) {
        boolean primaryTaken = false;
        Long primary = null;
        for (JsonNode d : iterable(list)) {
            String code = text(d, "ICD_CODE");
            Long icdId = icd(code);
            if (icdId == null) {
                skipped.add("diagnosis " + code + ": ICD code not in Ask");
                continue;
            }
            PatientDiagnosis row = new PatientDiagnosis();
            row.setPatient(patient);
            row.setEncounterId(encounterId);
            row.setDiagnosisId(icdId);
            row.setType(primaryTaken ? DiagnosisType.SECONDARY : DiagnosisType.PRIMARY);
            row.setSuspected(false);
            row.setMajor(!primaryTaken);
            if (!primaryTaken) {
                primary = icdId;
            }
            primaryTaken = true;
            em.persist(row);
        }
        return primary;
    }

    /**
     * Prescriptions, one per PRESCRIPTION_ID. Ask needs each medicine's active ingredient: GENERIC_NAME is matched to
     * an Ask active ingredient by name, else DRUG_NAME to an Ask brand (and its ingredient). The indication is the
     * visit's primary diagnosis. Route, frequency, duration and the partner's instructions go in the instructions.
     * A medicine Ask cannot match is listed in notTaken. Received again: replaced.
     */
    private void prescriptions(JsonNode list, Patient patient, PatientEncounter encounter, Long primaryIcd,
                               List<String> skipped) {
        Long encounterId = encounter.getId();
        em.createQuery("delete from PatientPrescriptionMedication m where m.prescriptionHeader.id in "
                        + "(select p.id from PatientPrescription p where p.encounterId = :id)")
                .setParameter("id", encounterId).executeUpdate();
        em.createQuery("delete from PatientPrescription p where p.encounterId = :id").setParameter("id", encounterId).executeUpdate();
        if (!list.isArray() || list.isEmpty()) {
            return;
        }
        String treatment = indicationTreatment();
        // no diagnosis of the visit is in Ask: the configured fallback code, so the prescriptions are not lost
        boolean fallback = primaryIcd == null;
        Long indication = fallback ? fallbackIcd() : primaryIcd;
        java.util.Map<String, PatientPrescription> headers = new java.util.LinkedHashMap<>();
        for (JsonNode m : iterable(list)) {
            String id = firstNonNull(text(m, "PRESCRIPTION_ID"), "-");
            String label = "prescription " + id + " '" + firstNonNull(text(m, "GENERIC_NAME"), text(m, "DRUG_NAME"), "?") + "'";
            if (indication == null) {
                skipped.add(label + ": no diagnosis in Ask for its indication");
                continue;
            }
            Long[] found = medicine(text(m, "GENERIC_NAME"), text(m, "DRUG_NAME"));
            if (found == null) {
                skipped.add(label + ": medicine not found in Ask");
                continue;
            }
            PatientPrescription header = headers.computeIfAbsent(id, k -> {
                PatientPrescription h = new PatientPrescription();
                h.setPatient(patient);
                h.setEncounterId(encounterId);
                java.time.LocalDate date = date(text(m, "PRESCRIBED_AT"));
                h.setPrescriptionDate(date != null ? date : encounter.getEncounterDate());
                h.setStatus(PrescriptionStatus.SUBMITTED);
                h.setFromFacilityId(encounter.getFacilityId());
                h.setFromDepartmentId(encounter.getDepartmentId());
                h.setSubmitedBy(BY);
                h.setSubmitedDate(firstNonNull(time(text(m, "PRESCRIBED_AT")), Instant.now()));
                em.persist(h);
                return h;
            });
            PatientPrescriptionMedication row = new PatientPrescriptionMedication();
            row.setPrescriptionHeader(header);
            row.setActiveIngredientId(found[0]);
            row.setMedicationsId(found[1]);
            row.setInstructionsType(PrescriptionInstructionsType.MANUAL_INSTRUCTIONS);
            row.setInstructions(prescriptionInstructions(m));
            BigDecimal quantity = positive(m.get("QUANTITY"));
            row.setQuantity(quantity);
            row.setIndicationUse(treatment);
            row.setIndicationIcd(indication);
            row.setChronicMedication(false);
            row.setStatus(PrescriptionStatus.SUBMITTED);
            row.setNotes(cut("From the partner hospital" + suffix(": ", text(m, "DRUG_NAME"))
                    + suffix(", prescribed by ", text(m, "PRESCRIBED_BY"))
                    + (fallback ? ". Indication not given (the visit's diagnosis is not in Ask)" : ""), 1000));
            em.persist(row);
        }
    }

    /** {Ask active ingredient id, Ask brand id or null}; null when Ask has neither the generic nor the brand. */
    Long[] medicine(String genericName, String drugName) {
        for (String name : genericNames(genericName)) {
            List<?> ids = em.createNativeQuery("select id from active_ingredients where lower(trim(name)) = :name order by id limit 1")
                    .setParameter("name", name).getResultList();
            if (!ids.isEmpty()) {
                return new Long[] {((Number) ids.get(0)).longValue(), null};
            }
        }
        if (drugName != null) {
            List<?> rows = em.createNativeQuery("select b.id, bi.active_ingredient_id from brand_medication b "
                            + "join brand_medication_active_ingredient bi on bi.brand_id = b.id "
                            + "where lower(trim(b.name)) = :name order by b.id, bi.id limit 1")
                    .setParameter("name", drugName.trim().toLowerCase(Locale.ROOT)).getResultList();
            if (!rows.isEmpty()) {
                Object[] r = (Object[]) rows.get(0);
                return new Long[] {((Number) r[1]).longValue(), ((Number) r[0]).longValue()};
            }
        }
        return null;
    }

    /** The generic name as sent, then without its strength ("paracetamol 500 mg" -> "paracetamol"), lower case. */
    static List<String> genericNames(String genericName) {
        if (genericName == null || genericName.isBlank()) {
            return List.of();
        }
        String full = genericName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        String bare = full.replaceAll("\\s*\\d[\\d.,]*\\s*(mg|mcg|g|ml|iu|units?|%|mg/ml|mg/\\d+\\s*ml)?\\b.*$", "").trim();
        return bare.isEmpty() || bare.equals(full) ? List.of(full) : List.of(full, bare);
    }

    /**
     * Inpatient drug orders (the partner's IN_DrugOrder / IN_DrugOrderItems) as Ask's medication orders, shown under
     * Medications Record. The medicine is matched like a prescription's; dose, unit, route, frequency and duration
     * are kept in the instruction text too. Status: cancelled when the partner gives a cancel reason, administered
     * when it was given at least once, NEW while waiting for the doctor's sign, else SUBMITTED. Received again: replaced.
     */
    private void medicationOrders(JsonNode list, Patient patient, PatientEncounter encounter, List<String> skipped) {
        em.createQuery("delete from UrgentCareMedicationOrder o where o.encounter.id = :id")
                .setParameter("id", encounter.getId()).executeUpdate();
        for (JsonNode m : iterable(list)) {
            Long[] found = medicine(text(m, "GENERIC_NAME"), text(m, "DRUG_NAME"));
            if (found == null) {
                skipped.add("medication order '" + firstNonNull(text(m, "GENERIC_NAME"), text(m, "DRUG_NAME"), "?")
                        + "': medicine not found in Ask");
                continue;
            }
            UrgentCareMedicationOrder row = new UrgentCareMedicationOrder();
            row.setPatient(patient);
            row.setEncounter(encounter);
            row.setActiveIngredientId(found[0]);
            row.setInstructionType(MedicationInstructionType.CUSTOM_INSTRUCTIONS);
            row.setInstructionText(orderInstructions(m));
            BigDecimal dose = positive(m.get("DOSE"));
            row.setDose(dose == null ? null : dose.setScale(0, java.math.RoundingMode.HALF_UP).longValue());
            row.setRoute(cut(clean(text(m, "ROUTE")), 100));
            row.setFrequency(frequency(text(m, "FREQUENCY"), text(m, "PRN_Indication")));
            row.setIsHighAlert(false);
            Instant ordered = time(text(m, "ORDER_DATETIME"));
            row.setSubmittedDate(ordered);
            row.setSubmittedBy(cut(text(m, "ORDERED_BY"), 50));
            String cancelReason = clean(text(m, "CANCEL_REASON"));
            String status = firstNonNull(text(m, "ORDER_STATUS"), "").toLowerCase(Locale.ROOT);
            JsonNode given = m.get("TIMES_ADMINISTERED");
            if (cancelReason != null || status.contains("cancel")) {
                row.setStatus(MedicationOrderStatus.CANCELLED);
                row.setCancelledBy(BY);
                row.setCancelledDate(firstNonNull(ordered, Instant.now()));
                row.setCancellationReason(cut(firstNonNull(cancelReason, "Cancelled at the partner hospital"), 250));
            } else if (given != null && given.asInt(0) > 0) {
                row.setStatus(MedicationOrderStatus.ADMINISTERED);
                row.setAdministeredBy(BY);
            } else if (status.contains("sign") || status.contains("draft")) {
                row.setStatus(MedicationOrderStatus.NEW);
            } else {
                row.setStatus(MedicationOrderStatus.SUBMITTED);
            }
            em.persist(row);
            em.flush();
            row.setOrderGroupId(row.getId());   // one order = its own group, as Ask's screens make it
        }
    }

    /** "<partner instructions>. Dose: 2 Tabs/Caps. Route: .. Frequency: .. Duration: .. Total: .. (home medication)" */
    static String orderInstructions(JsonNode m) {
        StringBuilder b = new StringBuilder(firstNonNull(clean(text(m, "INSTRUCTIONS")), ""));
        String dose = text(m, "DOSE");
        String unit = text(m, "DOSE_UNIT");
        if (dose != null || unit != null) {
            b.append(b.length() > 0 ? ". " : "").append("Dose: ").append(firstNonNull(dose, ""))
                    .append(unit == null ? "" : " " + unit);
        }
        b.append(suffix(b.length() > 0 ? ". Route: " : "Route: ", text(m, "ROUTE")));
        b.append(suffix(b.length() > 0 ? ". Frequency: " : "Frequency: ", text(m, "FREQUENCY")));
        b.append(suffix(b.length() > 0 ? ". Duration: " : "Duration: ", text(m, "DURATION")));
        b.append(suffix(b.length() > 0 ? ". Total: " : "Total: ", text(m, "TOTAL_UNITS")));
        b.append(suffix(b.length() > 0 ? ". As needed for: " : "As needed for: ", clean(text(m, "PRN_Indication"))));
        b.append(suffix(b.length() > 0 ? ". Partner status: " : "Partner status: ", clean(text(m, "ORDER_STATUS"))));
        if (m.path("IsHomeMedication").asBoolean(false)) {
            b.append(" (home medication)");
        }
        return b.length() == 0 ? null : b.toString();
    }

    /** The partner's "Every 8 hours", "STAT", ... as Ask's frequency; OTHER when there is no match (text in the instructions). */
    static MedFrequency frequency(String value, String prnIndication) {
        String f = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (f.isEmpty()) {
            return prnIndication != null && !prnIndication.isBlank() ? MedFrequency.AS_NEEDED : null;
        }
        if (f.contains("stat")) return MedFrequency.STAT;
        if (f.contains("prn") || f.contains("as needed")) return MedFrequency.AS_NEEDED;
        java.util.regex.Matcher hours = java.util.regex.Pattern.compile("every\\s*(\\d+)\\s*h").matcher(f);
        if (hours.find()) {
            return switch (hours.group(1)) {
                case "4" -> MedFrequency.EVERY_4_HOURS;
                case "6" -> MedFrequency.EVERY_6_HOURS;
                case "8" -> MedFrequency.EVERY_8_HOURS;
                case "12" -> MedFrequency.EVERY_12_HOURS;
                case "24" -> MedFrequency.ONCE_DAILY;
                default -> MedFrequency.OTHER;
            };
        }
        if (f.contains("once") || f.matches("1\\s*x\\s*day.*")) return MedFrequency.ONCE_DAILY;
        if (f.contains("twice") || f.matches("2\\s*x\\s*day.*")) return MedFrequency.TWICE_DAILY;
        if (f.contains("three") || f.matches("3\\s*x\\s*day.*")) return MedFrequency.THREE_TIMES_DAILY;
        if (f.contains("four") || f.matches("4\\s*x\\s*day.*")) return MedFrequency.FOUR_TIMES_DAILY;
        if (f.contains("bedtime")) return MedFrequency.AT_BEDTIME;
        return MedFrequency.OTHER;
    }

    /** The first fallback ICD code (inbound-fallback-icd-codes) Ask has; null when none is set or found. */
    private Long fallbackIcd() {
        String codes = properties.getInboundFallbackIcdCodes();
        if (codes == null || codes.isBlank()) {
            return null;
        }
        for (String code : codes.split(",")) {
            if (!code.isBlank()) {
                List<?> ids = em.createNativeQuery("select id from icd_diagnosis where upper(icd_code) = :code order by id limit 1")
                        .setParameter("code", code.trim().toUpperCase(Locale.ROOT)).getResultList();
                if (!ids.isEmpty()) {
                    return ((Number) ids.get(0)).longValue();
                }
            }
        }
        return null;
    }

    /** The "Treatment" indication (MED_INDICATION_USE / IND_TREATMENT) key. */
    private String indicationTreatment() {
        List<?> keys = em.createNativeQuery("select key::text from ap_lov_values where lov_code = 'MED_INDICATION_USE' "
                + "and value_code = 'IND_TREATMENT' limit 1").getResultList();
        return keys.isEmpty() ? "IND_TREATMENT" : String.valueOf(keys.get(0));
    }

    /** "<partner instructions>. Route: .. Frequency: .. Duration: .. (as needed)" */
    static String prescriptionInstructions(JsonNode m) {
        StringBuilder b = new StringBuilder();
        b.append(firstNonNull(clean(text(m, "INSTRUCTIONS")), ""));
        b.append(suffix(b.length() > 0 ? ". Route: " : "Route: ", text(m, "ROUTE")));
        b.append(suffix(b.length() > 0 ? ". Frequency: " : "Frequency: ", text(m, "FREQUENCY")));
        b.append(suffix(b.length() > 0 ? ". Duration: " : "Duration: ", text(m, "DURATION")));
        if (m.path("isPRN").asBoolean(false)) {
            b.append(" (as needed)");
        }
        return b.length() == 0 ? null : b.toString();
    }

    /**
     * The partner's past medical history, into the patient's history as free text (the way Ask's screens save a typed
     * entry: patientIsFree = true + the text). By CATEGORY: disease -> problems, family -> family history,
     * medication -> current medications, social -> social history, surgical -> surgical history, hospital ->
     * hospitalizations. The history belongs to the patient, not the visit: an entry the patient already has (same
     * text) is not added again.
     */
    private void history(JsonNode list, Patient patient, List<String> skipped) {
        for (JsonNode h : iterable(list)) {
            String category = firstNonNull(text(h, "CATEGORY"), "");
            String item = clean(text(h, "ITEM"));
            String details = clean(text(h, "DETAILS"));
            if (item == null && details == null) {
                continue;   // an empty line of the partner's form
            }
            String text = cut(item == null ? details : details == null ? item : item + " - " + details, 2000);
            Class<?> type = historyType(category);
            if (type == null) {
                skipped.add("history '" + category + "': no matching history in Ask");
                continue;
            }
            Long same = em.createQuery("select count(h) from " + type.getSimpleName()
                            + " h where h.patient.id = :p and h.freeText = :t and h.status = :active", Long.class)
                    .setParameter("p", patient.getId()).setParameter("t", text)
                    .setParameter("active", PatientHistoryStatus.ACTIVE).getSingleResult();
            if (same != null && same > 0) {
                continue;
            }
            java.util.Date date = legacyDate(text(h, "DATE"));
            Object row;
            if (type == PatientProblem.class) {
                PatientProblem r = new PatientProblem();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setByPatient(false);
                r.setSourceOfInformation("Partner hospital");
                r.setDateOfDiagnosis(date);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            } else if (type == FamilyHistory.class) {
                FamilyHistory r = new FamilyHistory();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            } else if (type == CurrentMedication.class) {
                CurrentMedication r = new CurrentMedication();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setStartDate(date);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            } else if (type == SocialHistory.class) {
                SocialHistory r = new SocialHistory();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            } else if (type == SurgicalHistory.class) {
                SurgicalHistory r = new SurgicalHistory();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setDateOfSurgery(date);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            } else {
                Hospitalization r = new Hospitalization();
                r.setPatient(patient);
                r.setPatientIsFree(true);
                r.setFreeText(text);
                r.setDateOfAdmission(date);
                r.setStatus(PatientHistoryStatus.ACTIVE);
                row = r;
            }
            em.persist(row);
        }
    }

    /** The Ask history a partner category goes to; null = none. */
    static Class<?> historyType(String category) {
        String c = category == null ? "" : category.toLowerCase(Locale.ROOT);
        if (c.contains("famil")) return FamilyHistory.class;
        if (c.contains("medic") || c.contains("drug")) return CurrentMedication.class;
        if (c.contains("social") || c.contains("habit")) return SocialHistory.class;
        if (c.contains("surg") || c.contains("operation")) return SurgicalHistory.class;
        if (c.contains("hospital") || c.contains("admission")) return Hospitalization.class;
        if (c.contains("disease") || c.contains("problem") || c.contains("medical") || c.contains("illness")) {
            return PatientProblem.class;
        }
        return null;
    }

    private java.util.Date legacyDate(String value) {
        Instant at = time(value);
        return at == null ? null : java.util.Date.from(at);
    }

    /** Weight and height (vital signs reading, else the visit header): one record, updated when received again. */
    private void bodyMeasurements(JsonNode visit, Patient patient, Long encounterId) {
        BigDecimal weight = null;
        BigDecimal height = null;
        for (JsonNode v : iterable(visit.path("vital_signs"))) {
            weight = firstNonNull(positive(v.get("WEIGHT")), weight);
            height = firstNonNull(positive(v.get("HEIGHT")), height);
        }
        JsonNode e = visit.path("encounter");
        weight = firstNonNull(weight, positive(e.get("ENCOUNTER_WEIGHT")), positive(e.get("PATIENT_WEIGHT")));
        height = firstNonNull(height, positive(e.get("ENCOUNTER_HEIGHT")), positive(e.get("PATIENT_HEIGHT")));
        if (weight == null || height == null) {
            return;   // both are required in Ask
        }
        BodyMeasurements row = em.createQuery(
                        "select b from BodyMeasurements b where b.encounterId = :id and b.isActive = true order by b.id",
                        BodyMeasurements.class)
                .setParameter("id", encounterId).getResultStream().findFirst().orElse(null);
        if (row == null) {
            row = new BodyMeasurements();
            row.setPatient(patient);
            row.setEncounterId(encounterId);
            row.setIsActive(true);
        }
        row.setWeight(weight);
        row.setHeight(height);
        if (row.getId() == null) {
            em.persist(row);
        }
    }

    /**
     * Allergies as named by the partner (no Ask allergen id). Saved as type OTHER with the partner's type in the
     * name ("Penicillin (Drug)"): Ask's screens show a typed name only for OTHER. Received again: updated in order,
     * those no longer sent are cancelled (their log keeps them, so they are never deleted).
     */
    private void allergies(JsonNode list, Long patientId, Long encounterId) {
        List<PatientAllergies> existing = new ArrayList<>(em.createQuery(
                        "select a from PatientAllergies a where a.encounterId = :id and a.status <> :cancelled order by a.id",
                        PatientAllergies.class)
                .setParameter("id", encounterId).setParameter("cancelled", PatientAllergyStatus.CANCELLED)
                .getResultList());
        int reused = 0;
        for (JsonNode a : iterable(list)) {
            String name = text(a, "ALLERGEN");
            if (name == null) {
                continue;
            }
            PatientAllergies row = reused < existing.size() ? existing.get(reused++) : new PatientAllergies();
            row.setPatientId(patientId);
            row.setEncounterId(encounterId);
            row.setAllergenType(AllergenTypes.OTHER);
            row.setAllergenName(cut(allergenName(name, text(a, "ALLERGY_TYPE")), 255));
            row.setNote(clean(text(a, "NOTE")));
            row.setStatus(PatientAllergyStatus.ACTIVE);
            row.setByPatient(false);
            row.setOnsetDateUndefined(true);
            row.setSourceOfInformation("Partner hospital");
            if (row.getId() == null) {
                em.persist(row);
            }
        }
        for (PatientAllergies left : existing.subList(reused, existing.size())) {
            left.setStatus(PatientAllergyStatus.CANCELLED);
            left.setCancelledBy(BY);
            left.setCancelledDate(Instant.now());
            left.setCancellationReason("No longer in the partner's visit");
        }
    }

    /** "Penicillin (Drug)": the partner's allergy type kept in the name. */
    static String allergenName(String name, String partnerType) {
        return partnerType == null ? name : name + " (" + partnerType + ")";
    }

    /**
     * Results as external results (Ask's own tables for results done elsewhere): laboratory lines -> external lab
     * results, radiology -> external radiology reports. Received again: replaced.
     */
    private void results(JsonNode list, Long patientId, Long encounterId, List<String> skipped) {
        em.createQuery("delete from ExternalLabResult r where r.encounterId = :id").setParameter("id", encounterId).executeUpdate();
        em.createQuery("delete from ExternalRadiologyReport r where r.encounterId = :id").setParameter("id", encounterId).executeUpdate();
        for (JsonNode r : iterable(list)) {
            String type = text(r, "ORDER_TYPE");
            String test = text(r, "TEST_NAME");
            java.time.LocalDate date = date(firstNonNull(text(r, "RESULT_DATETIME"), text(r, "APPROVE_DATETIME"), text(r, "ORDERED_AT")));
            if (type != null && type.toLowerCase(Locale.ROOT).startsWith("radiolog")) {
                String report = firstNonNull(meaningful(text(r, "TESTER_NOTES")), meaningful(text(r, "RADIOLOGY_OPINION")),
                        meaningful(text(r, "RESULT_VALUE")));
                ExternalRadiologyReport row = new ExternalRadiologyReport();
                row.setPatientId(patientId);
                row.setEncounterId(encounterId);
                row.setTestName(cut(firstNonNull(test, text(r, "TEST_CODE"), "Radiology"), 255));
                row.setReportDate(date);
                row.setReport(report);
                row.setPhysicianName(cut(text(r, "APPROVED_BY"), 255));
                row.setTranslated(false);
                em.persist(row);
                continue;
            }
            String name = text(r, "RESULT_NAME");
            String testName = name == null ? test : test == null || name.equalsIgnoreCase(test) ? name : name + " (" + test + ")";
            if (testName == null) {
                skipped.add("result without a test name");
                continue;
            }
            ExternalLabResult row = new ExternalLabResult();
            row.setPatientId(patientId);
            row.setEncounterId(encounterId);
            row.setTestName(cut(testName, 255));
            row.setResultDate(date);
            row.setResultValue(cut(text(r, "RESULT_VALUE"), 255));
            row.setUnit(cut(text(r, "UNIT"), 50));
            row.setNormalRangeValue(cut(text(r, "REFERENCE_RANGE"), 150));
            row.setMarker(marker(text(r, "FLAG")));
            row.setPhysicianName(cut(text(r, "APPROVED_BY"), 255));
            row.setRawExtractedText(meaningful(text(r, "TESTER_NOTES")));
            row.setTranslated(false);
            em.persist(row);
        }
    }

    static TestResultMarker marker(String flag) {
        String f = flag == null ? "" : flag.trim().toUpperCase(Locale.ROOT);
        if (f.isEmpty()) return null;
        if (f.startsWith("N")) return TestResultMarker.NORMAL_MARKER;
        if (f.contains("CRIT") || f.contains("PANIC")) {
            return f.contains("L") && !f.contains("H") ? TestResultMarker.CRITICAL_LOWER : TestResultMarker.CRITICAL_UPPER;
        }
        if (f.startsWith("H") || f.contains("HIGH")) return TestResultMarker.UPPER_LIMIT;
        if (f.startsWith("L") || f.contains("LOW")) return TestResultMarker.LOWER_LIMIT;
        if (f.startsWith("A")) return TestResultMarker.ABNORMAL_MARKER;
        return TestResultMarker.UNKNOWN;
    }

    /**
     * Clinical notes as progress notes. Received again: updated in order; those no longer sent are cancelled (their
     * log keeps them, so they are never deleted).
     */
    private void clinicalNotes(JsonNode list, Patient patient, PatientEncounter encounter) {
        List<ProgressNote> existing = new ArrayList<>(em.createQuery(
                        "select n from ProgressNote n where n.encounter.id = :id and n.cancelledDate is null order by n.id",
                        ProgressNote.class)
                .setParameter("id", encounter.getId()).getResultList());
        int reused = 0;
        for (JsonNode n : iterable(list)) {
            String text = noteText(n);
            if (text == null) {
                continue;
            }
            ProgressNote row = reused < existing.size() ? existing.get(reused++) : new ProgressNote();
            row.setPatient(patient);
            row.setEncounter(encounter);
            row.setNoteText(text);
            if (row.getId() == null) {
                em.persist(row);
            }
        }
        for (ProgressNote left : existing.subList(reused, existing.size())) {
            left.setCancelledBy(BY);
            left.setCancelledDate(Instant.now());
            left.setCancellationReason("No longer in the partner's visit");
        }
    }

    /** "<type> - <author, specialty> - <time>" then the note, its exam and its plan. */
    static String noteText(JsonNode n) {
        String body = clean(text(n, "NOTE_TEXT"));
        String exam = clean(text(n, "O_PHYSICAL_EXAM"));
        String plan = clean(text(n, "P_PLAN"));
        if (body == null && exam == null && plan == null) {
            return null;
        }
        StringBuilder b = new StringBuilder("[Partner hospital]");
        b.append(suffix(" ", clean(text(n, "NOTE_TYPE"))));
        b.append(suffix(" - ", text(n, "AUTHOR"))).append(suffix(", ", text(n, "AUTHOR_SPECIALTY")));
        b.append(suffix(" - ", text(n, "NOTE_DATETIME")));
        if (body != null) b.append("\n").append(body);
        if (exam != null) b.append("\nExam: ").append(exam);
        if (plan != null) b.append("\nPlan: ").append(plan);
        return b.toString();
    }

    /** "0", "" and the like carry nothing. */
    private static String meaningful(String s) {
        return s == null || s.isBlank() || s.trim().equals("0") ? null : s.trim();
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private java.time.LocalDate date(String value) {
        Instant at = time(value);
        return at == null ? null : LocalDateTime.ofInstant(at, ZoneId.of(properties.getInboundTimeZone())).toLocalDate();
    }

    /** The Ask ICD diagnosis of a code: the code itself, else its nearest parent code Ask has (G90.521 -> G90.52 ...). */
    Long icd(String code) {
        if (code == null) {
            return null;
        }
        String c = code.trim().toUpperCase(Locale.ROOT);
        while (c.length() >= 3) {
            List<?> ids = em.createNativeQuery("select id from icd_diagnosis where upper(icd_code) = :code order by id limit 1")
                    .setParameter("code", c).getResultList();
            if (!ids.isEmpty()) {
                return ((Number) ids.get(0)).longValue();
            }
            c = c.substring(0, c.length() - 1);
            if (c.endsWith(".")) {
                c = c.substring(0, c.length() - 1);
            }
        }
        return null;
    }

    /** Mapped name, else an Ask department with the same name, else the default. */
    Long department(String name) {
        if (name != null) {
            String key = name.trim().toLowerCase(Locale.ROOT);
            Long mapped = properties.getInboundDepartments().get(key);
            if (mapped != null) {
                return mapped;
            }
            List<?> ids = em.createNativeQuery("select id from department where lower(trim(name)) = :name order by id limit 1")
                    .setParameter("name", key).getResultList();
            if (!ids.isEmpty()) {
                return ((Number) ids.get(0)).longValue();
            }
        }
        return properties.getInboundDefaultDepartmentId();
    }

    static EncounterType type(String partnerType) {
        String t = partnerType == null ? "" : partnerType.toLowerCase(Locale.ROOT);
        if (t.contains("emergency")) return EncounterType.EMERGENCY;
        if (t.contains("inpatient") || t.contains("admission")) return EncounterType.INPATIENT;
        if (t.contains("day")) return EncounterType.DAYCASE;
        return EncounterType.CLINIC;
    }

    /** ESI 1-2 (or an emergency level saying so) = urgent. */
    private static boolean urgent(JsonNode e) {
        JsonNode esi = e.get("ESI_FINAL");
        if (esi != null && esi.canConvertToInt() && esi.asInt() >= 1 && esi.asInt() <= 2) {
            return true;
        }
        String level = text(e, "EMERGENCY_LEVEL");
        return level != null && level.toLowerCase(Locale.ROOT).matches(".*(urgent|emergent|critical|resus).*")
                && !level.toLowerCase(Locale.ROOT).contains("non");
    }

    private static String notes(JsonNode e) {
        StringBuilder b = new StringBuilder("Visit at the partner hospital");
        b.append(suffix(": ", text(e, "FACILITY"))).append(suffix(", ", text(e, "DEPARTMENT")));
        b.append(suffix(". Physician: ", text(e, "ATTENDING_PHYSICIAN")));
        b.append(suffix(". Partner status: ", text(e, "ENCOUNTER_STATUS")));
        b.append(suffix(". Condition: ", clean(text(e, "PATIENT_CONDITION"))));
        b.append(suffix(". Notes: ", clean(text(e, "ENCOUNTER_MEDICAL_NOTES"))));
        b.append(suffix(". Recommendation: ", clean(text(e, "RECOMMENDATION"))));
        return b.toString();
    }

    /** The partner's dates have no zone: read in inbound-time-zone. */
    Instant time(String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(value).atZone(ZoneId.of(properties.getInboundTimeZone())).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return ZonedDateTime.parse(value).toInstant();
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    // ---- small helpers -----------------------------------------------------------------------------

    private static Iterable<JsonNode> iterable(JsonNode node) {
        return node != null && node.isArray() ? node : List.of();
    }

    static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        if (v == null || v.isNull() || v.isContainerNode()) {
            return null;
        }
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }

    /** A number above zero (the partner sends 0 or "" for "not measured"), else null. */
    static BigDecimal positive(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            BigDecimal n = new BigDecimal(v.asText().trim());
            return n.signum() > 0 ? n : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer positiveInt(JsonNode v) {
        BigDecimal n = positive(v);
        return n == null ? null : n.setScale(0, java.math.RoundingMode.HALF_UP).intValue();
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String suffix(String prefix, String value) {
        return value == null ? "" : prefix + value;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }
}
