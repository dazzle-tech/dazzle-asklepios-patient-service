package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.Appointment;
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
        encounter.setPhysicalExaminationSummery(clean(text(e, "PHYSICAL_EXAMINATION")));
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
        diagnoses(visit.path("diagnoses"), patient, encounterId, skipped);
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

    private void diagnoses(JsonNode list, Patient patient, Long encounterId, List<String> skipped) {
        boolean primaryTaken = false;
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
            primaryTaken = true;
            em.persist(row);
        }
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
