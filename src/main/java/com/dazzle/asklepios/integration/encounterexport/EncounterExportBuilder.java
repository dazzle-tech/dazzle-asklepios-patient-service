package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.client.setup.DepartmentClient;
import com.dazzle.asklepios.client.setup.DiagnosticTestClient;
import com.dazzle.asklepios.client.setup.FacilityClient;
import com.dazzle.asklepios.client.setup.ICDTreeClient;
import com.dazzle.asklepios.client.setup.PractitionerClient;
import com.dazzle.asklepios.client.setup.dto.DepartmentDTO;
import com.dazzle.asklepios.client.setup.dto.DiagnosticTestSetupDTO;
import com.dazzle.asklepios.client.setup.dto.FacilityDTO;
import com.dazzle.asklepios.client.setup.dto.ICDDiagnosisDTO;
import com.dazzle.asklepios.client.setup.dto.PractitionerDTO;
import com.dazzle.asklepios.domain.AdditionalMeasurements;
import com.dazzle.asklepios.domain.ApLovValue;
import com.dazzle.asklepios.domain.BodyMeasurements;
import com.dazzle.asklepios.domain.ChiefComplain;
import com.dazzle.asklepios.domain.Consultation;
import com.dazzle.asklepios.domain.DiagnosticOrder;
import com.dazzle.asklepios.domain.DiagnosticOrderTest;
import com.dazzle.asklepios.domain.DiagnosticOrderTestCollectedSample;
import com.dazzle.asklepios.domain.DiagnosticOrderTestReport;
import com.dazzle.asklepios.domain.DiagnosticOrderTestResult;
import com.dazzle.asklepios.domain.EncounterAssessment;
import com.dazzle.asklepios.domain.EncounterAssignToBed;
import com.dazzle.asklepios.domain.EncounterDischargeLog;
import com.dazzle.asklepios.domain.EncounterPlan;
import com.dazzle.asklepios.domain.EncounterVaccination;
import com.dazzle.asklepios.domain.GeneralAssessment;
import com.dazzle.asklepios.domain.PainAssessment;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientAllergies;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientFamilyEducation;
import com.dazzle.asklepios.domain.PatientObservationsComplaints;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.domain.PatientPrescription;
import com.dazzle.asklepios.domain.PatientProcedure;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.PatientSickLeave;
import com.dazzle.asklepios.domain.PatientWarnings;
import com.dazzle.asklepios.domain.ProgressNote;
import com.dazzle.asklepios.domain.RandomBloodSugar;
import com.dazzle.asklepios.domain.ReferralRequest;
import com.dazzle.asklepios.domain.ReviewOfSystem;
import com.dazzle.asklepios.domain.TelephonicConsultation;
import com.dazzle.asklepios.domain.UrgentCareMedicationOrder;
import com.dazzle.asklepios.domain.VitalSigns;
import com.dazzle.asklepios.repository.ApLovValueRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.metamodel.EntityType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Builds one JSON document with everything recorded in a visit (encounter): the visit itself, its patient and
 * every medical record linked to it, with lab/radiology results under their orders. Records are exported with
 * all their columns (see {@link EntityFlattener}); LOV keys become {@code {code, display}}.
 * Only builds the document; how and where it is sent is decided later.
 */
@Service
@Transactional(readOnly = true)
public class EncounterExportBuilder {

    public static final String ENCOUNTER_CLOSED = "ENCOUNTER_CLOSED";
    public static final String VERSION = "1.0";

    private static final Logger LOG = LoggerFactory.getLogger(EncounterExportBuilder.class);
    private static final Pattern LOV_KEY = Pattern.compile("\\d{12,20}");

    /** JSON name -> records linked to the visit. Phase 1: what any visit can have (no specialty sheets). */
    static final Map<String, Class<?>> SECTIONS = new LinkedHashMap<>();

    static {
        SECTIONS.put("chiefComplaints", ChiefComplain.class);
        SECTIONS.put("observationsComplaints", PatientObservationsComplaints.class);
        SECTIONS.put("reviewOfSystems", ReviewOfSystem.class);
        SECTIONS.put("vitalSigns", VitalSigns.class);
        SECTIONS.put("bodyMeasurements", BodyMeasurements.class);
        SECTIONS.put("additionalMeasurements", AdditionalMeasurements.class);
        SECTIONS.put("randomBloodSugar", RandomBloodSugar.class);
        SECTIONS.put("painAssessments", PainAssessment.class);
        SECTIONS.put("generalAssessments", GeneralAssessment.class);
        SECTIONS.put("allergies", PatientAllergies.class);
        SECTIONS.put("warnings", PatientWarnings.class);
        SECTIONS.put("diagnoses", PatientDiagnosis.class);
        SECTIONS.put("progressNotes", ProgressNote.class);
        SECTIONS.put("assessments", EncounterAssessment.class);
        SECTIONS.put("plans", EncounterPlan.class);
        SECTIONS.put("prescriptions", PatientPrescription.class);
        SECTIONS.put("urgentCareMedicationOrders", UrgentCareMedicationOrder.class);
        SECTIONS.put("procedures", PatientProcedure.class);
        SECTIONS.put("diagnosticOrders", DiagnosticOrder.class);
        SECTIONS.put("consultations", Consultation.class);
        SECTIONS.put("telephonicConsultations", TelephonicConsultation.class);
        SECTIONS.put("referrals", ReferralRequest.class);
        SECTIONS.put("vaccinations", EncounterVaccination.class);
        SECTIONS.put("familyEducation", PatientFamilyEducation.class);
        SECTIONS.put("sickLeaves", PatientSickLeave.class);
        SECTIONS.put("servicesAndProducts", PatientServiceAndProduct.class);
        SECTIONS.put("bedAssignments", EncounterAssignToBed.class);
        SECTIONS.put("dischargeLog", EncounterDischargeLog.class);
    }

    /** Child lists kept inside their record (all other child lists are left out). */
    private static final Map<Class<?>, Set<String>> EXPAND = Map.of(PatientPrescription.class, Set.of("medications"));

    private final EntityManager em;
    private final PatientPartnerLinkRepository links;
    private final ApLovValueRepository lovValues;
    private final FacilityClient facilities;
    private final DepartmentClient departments;
    private final PractitionerClient practitioners;
    private final DiagnosticTestClient diagnosticTests;
    private final ICDTreeClient icd;

    public EncounterExportBuilder(EntityManager em, PatientPartnerLinkRepository links, ApLovValueRepository lovValues,
                                  FacilityClient facilities, DepartmentClient departments,
                                  PractitionerClient practitioners, DiagnosticTestClient diagnosticTests,
                                  ICDTreeClient icd) {
        this.em = em;
        this.links = links;
        this.lovValues = lovValues;
        this.facilities = facilities;
        this.departments = departments;
        this.practitioners = practitioners;
        this.diagnosticTests = diagnosticTests;
        this.icd = icd;
    }

    public Map<String, Object> build(Long encounterId) {
        PatientEncounter encounter = em.find(PatientEncounter.class, encounterId);
        if (encounter == null) {
            throw new BadRequestAlertException("Encounter not found", "encounterExport", "encounter.notfound");
        }
        EntityFlattener flattener = new EntityFlattener(em.getEntityManagerFactory().getPersistenceUnitUtil());

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("messageId", UUID.randomUUID().toString());
        message.put("messageType", ENCOUNTER_CLOSED);
        message.put("version", VERSION);
        message.put("generatedAt", Instant.now().toString());
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("system", "ASK");
        source.put("facilityId", encounter.getFacilityId());
        message.put("source", source);
        message.put("patient", patient(encounter.getPatient()));
        message.put("encounter", encounter(encounter, flattener));

        Map<String, Object> clinical = new LinkedHashMap<>();
        SECTIONS.forEach((name, type) -> clinical.put(name, section(type, encounterId, flattener)));
        addIcd(castList(clinical.get("diagnoses")));
        clinical.put("diagnosticOrders", diagnosticOrders(castList(clinical.get("diagnosticOrders")), flattener));
        message.put("clinical", clinical);

        resolveLovs(message);
        return message;
    }

    // ---- visit and patient ---------------------------------------------------------------------------

    private Map<String, Object> patient(Patient p) {
        Map<String, Object> patient = new LinkedHashMap<>();
        if (p == null) {
            return patient;
        }
        String partnerId = links.findByPatientId(p.getId()).map(PatientPartnerLink::getPartnerPatientId).orElse(null);
        // one id for both systems: <Ask id>_<partner id>, or the Ask id alone until the partner accepts the patient
        patient.put("id", partnerId == null ? String.valueOf(p.getId()) : p.getId() + "_" + partnerId);
        patient.put("askPatientId", p.getId());
        patient.put("targetPatientId", partnerId);
        patient.put("mrn", p.getMedicalRecordNumber());
        patient.put("firstName", p.getFirstName());
        patient.put("secondName", p.getSecondName());
        patient.put("thirdName", p.getThirdName());
        patient.put("lastName", p.getLastName());
        patient.put("gender", p.getSexAtBirth() == null ? null : p.getSexAtBirth().name());
        patient.put("dateOfBirth", p.getDateOfBirth() == null ? null : p.getDateOfBirth().toString());
        return patient;
    }

    private Map<String, Object> encounter(PatientEncounter e, EntityFlattener flattener) {
        Map<String, Object> out = flattener.flatten(e);
        out.put("facilityName", quietly(() -> {
            FacilityDTO f = facilities.getFacility(e.getFacilityId());
            return f == null ? null : f.name();
        }, e.getFacilityId()));
        out.put("departmentName", quietly(() -> {
            DepartmentDTO d = departments.getDepartmentInternal(e.getDepartmentId());
            return d == null ? null : d.name();
        }, e.getDepartmentId()));
        out.put("practitioner", quietly(() -> {
            PractitionerDTO p = practitioners.getPractitionerInternal(e.getPractitionerId());
            if (p == null) {
                return null;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id());
            m.put("name", (nonNull(p.firstName()) + " " + nonNull(p.lastName())).trim());
            m.put("specialty", p.specialty());
            return m;
        }, e.getPractitionerId()));
        out.values().removeIf(Objects::isNull);
        return out;
    }

    // ---- medical records -----------------------------------------------------------------------------

    /** All records of one table for the visit, oldest first; a table that cannot be read is reported, not fatal. */
    private Object section(Class<?> type, Long encounterId, EntityFlattener flattener) {
        try {
            EntityType<?> entity = em.getMetamodel().entity(type);
            String path = has(entity, "encounterId") ? "e.encounterId"
                    : has(entity, "encounter") ? "e.encounter.id" : null;
            if (path == null) {
                return List.of();
            }
            List<?> rows = em.createQuery("select e from " + entity.getName() + " e where " + path
                    + " = :id order by e.id", type).setParameter("id", encounterId).getResultList();
            Set<String> expand = EXPAND.getOrDefault(type, Set.of());
            return rows.stream().map(r -> flattener.flatten(r, expand)).collect(Collectors.toList());
        } catch (Exception e) {
            LOG.warn("[ENCOUNTER-EXPORT] encounterId={} could not read {}: {}", encounterId, type.getSimpleName(),
                    e.getMessage());
            return Map.of("error", "not read: " + e.getClass().getSimpleName());
        }
    }

    /** Orders with their tests; each test with its setup name, samples, results and report. */
    private List<Map<String, Object>> diagnosticOrders(List<Map<String, Object>> orders, EntityFlattener flattener) {
        if (orders.isEmpty()) {
            return orders;
        }
        List<Long> orderIds = orders.stream().map(o -> (Long) o.get("id")).toList();
        List<Map<String, Object>> tests = em.createQuery(
                        "select t from DiagnosticOrderTest t where t.orderId in :ids order by t.id",
                        DiagnosticOrderTest.class)
                .setParameter("ids", orderIds).getResultList().stream().map(flattener::flatten)
                .collect(Collectors.toList());
        List<Long> testIds = tests.stream().map(t -> (Long) t.get("id")).toList();

        Map<Long, List<Map<String, Object>>> samples =
                byOrderTest(DiagnosticOrderTestCollectedSample.class, testIds, flattener);
        Map<Long, List<Map<String, Object>>> results = byOrderTest(DiagnosticOrderTestResult.class, testIds, flattener);
        Map<Long, List<Map<String, Object>>> reports = byOrderTest(DiagnosticOrderTestReport.class, testIds, flattener);
        Map<Long, DiagnosticTestSetupDTO> setup = testSetup(tests);

        for (Map<String, Object> t : tests) {
            Long id = (Long) t.get("id");
            DiagnosticTestSetupDTO s = setup.get(t.get("testId"));
            if (s != null) {
                Map<String, Object> test = new LinkedHashMap<>();
                test.put("name", s.name());
                test.put("type", s.type() == null ? null : s.type().name());
                test.put("internalCode", s.internalCode());
                test.put("loincCode", s.loincCode());
                test.put("loincDescription", s.loincDescription());
                test.values().removeIf(Objects::isNull);
                t.put("test", test);
            }
            t.put("samples", samples.getOrDefault(id, List.of()));
            t.put("results", results.getOrDefault(id, List.of()));
            t.put("reports", reports.getOrDefault(id, List.of()));
        }
        Map<Object, List<Map<String, Object>>> byOrder = tests.stream()
                .collect(Collectors.groupingBy(t -> t.get("orderId"), LinkedHashMap::new, Collectors.toList()));
        orders.forEach(o -> o.put("tests", byOrder.getOrDefault(o.get("id"), List.of())));
        return orders;
    }

    private Map<Long, List<Map<String, Object>>> byOrderTest(Class<?> type, List<Long> testIds,
                                                             EntityFlattener flattener) {
        if (testIds.isEmpty()) {
            return Map.of();
        }
        try {
            String name = em.getMetamodel().entity(type).getName();
            return em.createQuery("select r from " + name + " r where r.orderTestId in :ids order by r.id", type)
                    .setParameter("ids", testIds).getResultList().stream().map(flattener::flatten)
                    .collect(Collectors.groupingBy(r -> (Long) r.get("orderTestId"), LinkedHashMap::new,
                            Collectors.toList()));
        } catch (Exception e) {
            LOG.warn("[ENCOUNTER-EXPORT] could not read {}: {}", type.getSimpleName(), e.getMessage());
            return Map.of();
        }
    }

    private Map<Long, DiagnosticTestSetupDTO> testSetup(List<Map<String, Object>> tests) {
        List<Long> ids = tests.stream().map(t -> t.get("testId")).filter(Long.class::isInstance)
                .map(Long.class::cast).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<DiagnosticTestSetupDTO> found = quietly(() -> diagnosticTests.getDiagnosticTestsByIds(ids), ids);
        return found == null ? Map.of() : found.stream()
                .collect(Collectors.toMap(DiagnosticTestSetupDTO::id, Function.identity(), (a, b) -> a));
    }

    private void addIcd(List<Map<String, Object>> diagnoses) {
        Map<Long, ICDDiagnosisDTO> cache = new HashMap<>();
        for (Map<String, Object> d : diagnoses) {
            if (!(d.get("diagnosisId") instanceof Long id)) {
                continue;
            }
            ICDDiagnosisDTO dto = cache.containsKey(id) ? cache.get(id) : quietly(() -> icd.getDiagnosisById(id), id);
            cache.put(id, dto);
            if (dto != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", dto.icdCode());
                m.put("shortDescription", dto.icdShortDescription());
                m.put("fullDescription", dto.icdFullDescription());
                m.values().removeIf(Objects::isNull);
                d.put("icd", m);
            }
        }
    }

    // ---- LOVs ----------------------------------------------------------------------------------------

    /** Every text that is a known LOV key becomes {code: key, display}; other numbers are left as they are. */
    void resolveLovs(Object root) {
        Set<String> keys = new HashSet<>();
        collect(root, keys);
        if (keys.isEmpty()) {
            return;
        }
        Map<String, ApLovValue> lov = new HashMap<>();
        List<String> all = new ArrayList<>(keys);
        for (int i = 0; i < all.size(); i += 500) {
            lovValues.findByKeyIn(all.subList(i, Math.min(all.size(), i + 500))).forEach(v -> lov.put(v.getKey(), v));
        }
        if (!lov.isEmpty()) {
            replace(root, lov);
        }
    }

    private static void collect(Object node, Set<String> keys) {
        if (node instanceof Map<?, ?> m) {
            m.values().forEach(v -> collect(v, keys));
        } else if (node instanceof Collection<?> c) {
            c.forEach(v -> collect(v, keys));
        } else if (node instanceof String s && LOV_KEY.matcher(s).matches()) {
            keys.add(s);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object replace(Object node, Map<String, ApLovValue> lov) {
        if (node instanceof Map<?, ?> m) {
            try {
                ((Map<Object, Object>) m).replaceAll((k, v) -> replace(v, lov));
            } catch (UnsupportedOperationException ignored) {
                // a read-only map from an entity column: left as it is
            }
            return m;
        }
        if (node instanceof List<?> l) {
            try {
                ((List<Object>) l).replaceAll(v -> replace(v, lov));
            } catch (UnsupportedOperationException ignored) {
                // read-only list: left as it is
            }
            return l;
        }
        if (node instanceof String s && lov.containsKey(s)) {
            Map<String, Object> coded = new LinkedHashMap<>();
            coded.put("code", s);
            coded.put("display", lov.get(s).getLovDisplayVale());
            return coded;
        }
        return node;
    }

    // ---- helpers -------------------------------------------------------------------------------------

    private static boolean has(EntityType<?> type, String attribute) {
        try {
            type.getAttribute(attribute);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return value instanceof List<?> l ? (List<Map<String, Object>>) l : new ArrayList<>();
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    /** Names from setup-service are extras: a failure leaves them out instead of failing the export. */
    private static <T> T quietly(Supplier<T> call, Object id) {
        if (id == null) {
            return null;
        }
        try {
            return call.get();
        } catch (Exception e) {
            LOG.debug("[ENCOUNTER-EXPORT] setup lookup for {} failed: {}", id, e.getMessage());
            return null;
        }
    }
}
