package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.Appointment;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.VitalSigns;
import com.dazzle.asklepios.domain.enumeration.AppointmentStatus;
import com.dazzle.asklepios.domain.enumeration.DiagnosisType;
import com.dazzle.asklepios.domain.enumeration.EncounterBillingStatus;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.TemplateType;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PartnerVisitImporterTest {

    private final EntityManager em = mock(EntityManager.class);
    private final PartnerProperties properties = new PartnerProperties();
    private final PartnerVisitImporter importer = new PartnerVisitImporter(em, properties, new ObjectMapper());
    private final List<Object> persisted = new ArrayList<>();
    private PatientEncounter existing;
    private List<VitalSigns> existingVitals = List.of();
    /** ICD codes Ask has, with their ids. */
    private final Map<String, Long> icd = Map.of("J02.9", 4166L, "G90.5", 777L);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties.setInboundDepartments(Map.of("emergency department", 2L));
        properties.setInboundDefaultDepartmentId(3L);
        when(em.getReference(eq(Patient.class), any())).thenAnswer(i -> {
            Patient p = new Patient();
            p.setId(i.getArgument(1));
            return p;
        });
        long[] ids = {100};
        doAnswer(i -> {
            Object o = i.getArgument(0);
            persisted.add(o);
            if (o instanceof PatientEncounter e) e.setId(ids[0]++);
            if (o instanceof Appointment a) a.setId(ids[0]++);
            return null;
        }).when(em).persist(any());

        // any other typed query (allergies, notes, measurements already in the visit): none
        when(em.createQuery(anyString(), any(Class.class))).thenAnswer(i -> {
            TypedQuery<Object> q = mock(TypedQuery.class);
            when(q.setParameter(anyString(), any())).thenReturn(q);
            when(q.getResultList()).thenReturn(List.of());
            when(q.getResultStream()).thenAnswer(r -> Stream.empty());
            return q;
        });

        TypedQuery<PatientEncounter> byPartnerId = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(PatientEncounter.class))).thenReturn(byPartnerId);
        when(byPartnerId.setParameter(anyString(), any())).thenReturn(byPartnerId);
        when(byPartnerId.getResultStream()).thenAnswer(i -> Stream.ofNullable(existing));

        TypedQuery<VitalSigns> activeVitals = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(VitalSigns.class))).thenReturn(activeVitals);
        when(activeVitals.setParameter(anyString(), any())).thenReturn(activeVitals);
        when(activeVitals.getResultList()).thenAnswer(i -> existingVitals);

        Query delete = mock(Query.class);
        when(em.createQuery(anyString())).thenReturn(delete);
        when(delete.setParameter(anyString(), any())).thenReturn(delete);

        when(em.createNativeQuery(anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Query q = mock(Query.class);
            Object[] param = new Object[1];
            when(q.setParameter(anyString(), any())).thenAnswer(p -> {
                param[0] = p.getArgument(1);
                return q;
            });
            if (sql.contains("from icd_diagnosis")) {
                when(q.getResultList()).thenAnswer(r -> icd.containsKey(param[0]) ? List.of(icd.get(param[0])) : List.of());
            } else if (sql.contains("from active_ingredients")) {
                when(q.getResultList()).thenAnswer(r -> "amlodipine".equals(param[0]) ? List.of(5012L)
                        : "paracetamol".equals(param[0]) ? List.of(5199L) : List.of());
            } else if (sql.contains("from brand_medication")) {
                when(q.getResultList()).thenAnswer(r -> "panadol 500mg tab".equals(param[0])
                        ? List.of((Object) new Object[] {1L, 5199L}) : List.of());
            } else if (sql.contains("from ap_lov_values")) {
                when(q.getResultList()).thenReturn(List.of("3117947628386395"));
            } else if (sql.contains("to_regclass")) {
                when(q.getSingleResult()).thenReturn(null);   // no HL7 schema here
            } else if (sql.contains("from department")) {
                when(q.getResultList()).thenAnswer(r -> "general clinic".equals(param[0]) ? List.of(5L) : List.of());
            } else {
                when(q.getSingleResult()).thenReturn("E00255");
            }
            return q;
        });
    }

    private static String visit(String type, String department, String end, String vitals, String diagnoses) {
        return """
                {"encounter": {"ENCOUNTER_ID": "E08732", "PATIENT_ID": "1000002662", "ENCOUNTER_TYPE": "%s",
                  "DEPARTMENT": "%s", "FACILITY": "General Hospital", "ESI_FINAL": 5,
                  "ENCOUNTER_DATE_TIME": "2026-12-01T16:00:51.403", "ENCOUNTER_START_TIME": "2026-12-01T16:05:15.590",
                  "ENCOUNTER_END_TIME": %s, "CHIEF_COMPLAINT": "Sore throat", "ENCOUNTER_STATUS": "Open"},
                 "vital_signs": [%s], "diagnoses": [%s]}
                """.formatted(type, department, end, vitals, diagnoses);
    }

    private <T> List<T> of(Class<T> type) {
        return persisted.stream().filter(type::isInstance).map(type::cast).toList();
    }

    @Test
    void makesAClosedVisitWithAPastAppointment() throws Exception {
        PartnerVisitImporter.Imported done = importer.importVisit("E08731", 1251L, visit("Outpatient", "GENERAL CLINIC",
                "\"2026-12-01T16:35:00\"",
                "{\"TEMPERATURE\": \"37\", \"BP_SYSTOLIC\": 150.0, \"BP_DIASTOLIC\": 100.0, \"PULSE\": \"60.00\", "
                        + "\"RESPIRATORY_RATE\": \"0.00\", \"SPO2\": 100.0, \"RECORDED_BY\": \"Nurse\"}",
                "{\"ICD_CODE\": \"J02.9\"}"));

        assertThat(done.encounterNumber()).isEqualTo("E00255");
        assertThat(done.skipped()).isEmpty();

        Appointment a = of(Appointment.class).get(0);
        assertThat(a.getStatus()).isEqualTo(AppointmentStatus.COMPLETED);
        assertThat(a.getResourceType()).isEqualTo(TemplateType.DEPARTMENT);
        assertThat(a.getDepartmentId()).isEqualTo(5L);   // found by name
        assertThat(a.getStartDatetime()).isEqualTo(Instant.parse("2026-12-01T13:05:15.590Z"));   // Riyadh time
        assertThat(a.getEndDatetime()).isEqualTo(Instant.parse("2026-12-01T13:35:00Z"));

        PatientEncounter e = of(PatientEncounter.class).get(0);
        assertThat(e.getSource()).isEqualTo("PARTNER");
        assertThat(e.getPartnerEncounterId()).isEqualTo("E08731");
        assertThat(e.getEncounterType()).isEqualTo(EncounterType.CLINIC);
        assertThat(e.getStatus()).isEqualTo(TreatmentStatus.COMPLETED);
        assertThat(e.getBillingStatus()).isEqualTo(EncounterBillingStatus.FINANCIALLY_CLOSED);
        assertThat(e.getEncounterDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(e.getEncounterTime()).isEqualTo(LocalTime.of(16, 5, 15, 590_000_000));
        assertThat(e.getChiefComplaint()).isEqualTo("Sore throat");
        assertThat(e.getAppointment()).isSameAs(a);

        VitalSigns v = of(VitalSigns.class).get(0);
        assertThat(v.getBloodPressureSystolic()).isEqualTo(150);
        assertThat(v.getTemperature()).isEqualByComparingTo(new BigDecimal("37"));
        assertThat(v.getHeartRate()).isEqualTo(60);
        assertThat(v.getRespiratoryRate()).isZero();   // not measured: 0, as Ask saves it
        assertThat(v.getEncounterId()).isEqualTo(e.getId());

        PatientDiagnosis d = of(PatientDiagnosis.class).get(0);
        assertThat(d.getDiagnosisId()).isEqualTo(4166L);
        assertThat(d.getType()).isEqualTo(DiagnosisType.PRIMARY);
    }

    @Test
    void emergencyIsDischargedAndWhatAskCannotTakeIsListed() throws Exception {
        PartnerVisitImporter.Imported done = importer.importVisit("E08732", 1248L, visit("Emergency",
                "Emergency Department", "null",
                "{\"TEMPERATURE\": \"37\", \"PULSE\": \"\", \"SPO2\": 100.0}",
                "{\"ICD_CODE\": \"G90.521\"}, {\"ICD_CODE\": \"Z99.99\"}"));

        PatientEncounter e = of(PatientEncounter.class).get(0);
        assertThat(e.getEncounterType()).isEqualTo(EncounterType.EMERGENCY);
        assertThat(e.getStatus()).isEqualTo(TreatmentStatus.DISCHARGED);
        assertThat(e.getDischargeType()).isNotNull();
        assertThat(e.getDischargeAt()).isNotNull();
        assertThat(e.getDepartmentId()).isEqualTo(2L);   // mapped
        Appointment a = of(Appointment.class).get(0);
        assertThat(a.getEndDatetime()).isEqualTo(a.getStartDatetime().plus(PartnerVisitImporter.DEFAULT_LENGTH));
        assertThat(of(VitalSigns.class)).isEmpty();   // no blood pressure
        assertThat(of(PatientDiagnosis.class)).extracting(PatientDiagnosis::getDiagnosisId).containsExactly(777L);   // G90.5
        assertThat(done.skipped()).containsExactly("vital_signs[1]: no blood pressure or temperature",
                "diagnosis Z99.99: ICD code not in Ask");
    }

    @Test
    void receivedAgainUpdatesTheSameVisit() throws Exception {
        Appointment a = new Appointment();
        a.setId(7L);
        existing = new PatientEncounter();
        existing.setId(9L);
        existing.setAppointment(a);

        importer.importVisit("E08731", 1251L, visit("Outpatient", "GENERAL CLINIC", "null", "", ""));

        assertThat(persisted).isEmpty();   // nothing new: the visit and its appointment are updated
        assertThat(existing.getStatus()).isEqualTo(TreatmentStatus.COMPLETED);
        assertThat(a.getStatus()).isEqualTo(AppointmentStatus.COMPLETED);
    }

    @Test
    void receivedAgainUpdatesVitalSignsInPlaceAndNeverDeletesThem() throws Exception {
        Appointment a = new Appointment();
        a.setId(7L);
        existing = new PatientEncounter();
        existing.setId(9L);
        existing.setAppointment(a);
        VitalSigns first = new VitalSigns();
        first.setId(10L);
        first.setIsActive(true);
        VitalSigns second = new VitalSigns();
        second.setId(11L);
        second.setIsActive(true);
        existingVitals = List.of(first, second);

        importer.importVisit("E08731", 1251L, visit("Outpatient", "GENERAL CLINIC", "null",
                "{\"TEMPERATURE\": \"38.2\", \"BP_SYSTOLIC\": 118, \"BP_DIASTOLIC\": 76, \"PULSE\": 92}", ""));

        assertThat(of(VitalSigns.class)).isEmpty();   // nothing new: the first reading is updated
        assertThat(first.getBloodPressureSystolic()).isEqualTo(118);
        assertThat(first.getTemperature()).isEqualByComparingTo(new BigDecimal("38.2"));
        assertThat(first.getIsActive()).isTrue();
        assertThat(second.getIsActive()).isFalse();   // no longer sent: switched off, not deleted
        org.mockito.Mockito.verify(em, org.mockito.Mockito.never())
                .createQuery(org.mockito.ArgumentMatchers.contains("delete from VitalSigns"));
    }

    @Test
    void cannotBeMadeWithoutPatientOrDepartment() {
        assertThatThrownBy(() -> importer.importVisit("E1", null, visit("Outpatient", "X", "null", "", "")))
                .hasMessageContaining("patient");
        properties.setInboundDefaultDepartmentId(null);
        assertThatThrownBy(() -> importer.importVisit("E1", 1251L, visit("Outpatient", "Unknown ward", "null", "", "")))
                .hasMessageContaining("Unknown ward");
    }

    @Test
    void partnerValues() {
        assertThat(PartnerVisitImporter.type("Emergency")).isEqualTo(EncounterType.EMERGENCY);
        assertThat(PartnerVisitImporter.type("Inpatient")).isEqualTo(EncounterType.INPATIENT);
        assertThat(PartnerVisitImporter.type("Outpatient")).isEqualTo(EncounterType.CLINIC);
        assertThat(PartnerVisitImporter.type(null)).isEqualTo(EncounterType.CLINIC);
    }

    @Test
    void takesResultsAllergiesNotesAndMeasurementsIntoTheirOwnTables() throws Exception {
        String file = """
                {"encounter": {"ENCOUNTER_ID": "E08728", "PATIENT_ID": "1000002653", "ENCOUNTER_TYPE": "Inpatient",
                  "DEPARTMENT": "GENERAL CLINIC", "ENCOUNTER_START_TIME": "2026-11-18T14:07:32.067",
                  "CHIEF_COMPLAINT": "Epigastric pain", "EXAM_ON_ADMISSION": "Epigastric tenderness",
                  "PATIENT_CONDITION": "Alert, in pain"},
                 "vital_signs": [{"TEMPERATURE": "37.8", "BP_SYSTOLIC": 142.0, "BP_DIASTOLIC": 88.0, "PULSE": "98.00",
                                  "WEIGHT": 86.0, "HEIGHT": 178.0}],
                 "allergies": [{"ALLERGY_TYPE": "Drug", "ALLERGEN": "Penicillin", "NOTE": "rash"},
                               {"ALLERGY_TYPE": "Food", "ALLERGEN": "Peanuts", "NOTE": ""}],
                 "results": [
                   {"ORDER_TYPE": "Laboratory", "TEST_NAME": "complete blood count (cbc)", "RESULT_NAME": "WBC",
                    "RESULT_VALUE": "12.4", "UNIT": "x10^9 cells/L", "REFERENCE_RANGE": "3.9-10.2", "FLAG": "HIGH",
                    "RESULT_DATETIME": "2026-11-18T23:30:00", "APPROVED_BY": "Lab Doctor", "RADIOLOGY_OPINION": "0"},
                   {"ORDER_TYPE": "Radiology", "TEST_NAME": "CT Abdomen", "RADIOLOGY_OPINION": "0",
                    "TESTER_NOTES": "Oedematous pancreas, no collection.", "RESULT_DATETIME": "2026-11-19T10:00:00"}],
                 "clinical_notes": [{"NOTE_TYPE": "Follow Up Note ", "AUTHOR": "Dr A", "AUTHOR_SPECIALTY": "GP Physician",
                    "NOTE_DATETIME": "2026-11-19T09:00:00", "NOTE_TEXT": "Pain better.", "O_PHYSICAL_EXAM": "", "P_PLAN": "Start diet"},
                    {"NOTE_TEXT": "", "O_PHYSICAL_EXAM": "", "P_PLAN": ""}]}
                """;

        importer.importVisit("E08728", 1247L, file);

        PatientEncounter e = of(PatientEncounter.class).get(0);
        assertThat(e.getEncounterType()).isEqualTo(EncounterType.INPATIENT);
        assertThat(e.getPhysicalExaminationSummery()).isEqualTo("Epigastric tenderness");
        assertThat(e.getNotes()).contains("Condition: Alert, in pain");

        com.dazzle.asklepios.domain.BodyMeasurements m = of(com.dazzle.asklepios.domain.BodyMeasurements.class).get(0);
        assertThat(m.getWeight()).isEqualByComparingTo("86");
        assertThat(m.getHeight()).isEqualByComparingTo("178");

        List<com.dazzle.asklepios.domain.PatientAllergies> allergies = of(com.dazzle.asklepios.domain.PatientAllergies.class);
        assertThat(allergies).extracting(com.dazzle.asklepios.domain.PatientAllergies::getAllergenName)
                .containsExactly("Penicillin (Drug)", "Peanuts (Food)");
        assertThat(allergies).extracting(com.dazzle.asklepios.domain.PatientAllergies::getAllergenType)
                .containsOnly(com.dazzle.asklepios.domain.enumeration.AllergenTypes.OTHER);   // shown by name on Ask's screens
        assertThat(allergies.get(0).getAllergenId()).isNull();
        assertThat(allergies.get(0).getNote()).isEqualTo("rash");

        com.dazzle.asklepios.domain.ExternalLabResult lab = of(com.dazzle.asklepios.domain.ExternalLabResult.class).get(0);
        assertThat(lab.getTestName()).isEqualTo("WBC (complete blood count (cbc))");
        assertThat(lab.getResultValue()).isEqualTo("12.4");
        assertThat(lab.getNormalRangeValue()).isEqualTo("3.9-10.2");
        assertThat(lab.getMarker()).isEqualTo(com.dazzle.asklepios.domain.enumeration.diagnostictest.TestResultMarker.UPPER_LIMIT);
        assertThat(lab.getResultDate()).isEqualTo(LocalDate.of(2026, 11, 18));
        assertThat(lab.getEncounterId()).isEqualTo(e.getId());

        com.dazzle.asklepios.domain.ExternalRadiologyReport rad = of(com.dazzle.asklepios.domain.ExternalRadiologyReport.class).get(0);
        assertThat(rad.getTestName()).isEqualTo("CT Abdomen");
        assertThat(rad.getReport()).isEqualTo("Oedematous pancreas, no collection.");

        List<com.dazzle.asklepios.domain.ProgressNote> notes = of(com.dazzle.asklepios.domain.ProgressNote.class);
        assertThat(notes).hasSize(1);   // the empty note is left out
        assertThat(notes.get(0).getNoteText())
                .startsWith("[Partner hospital] Follow Up Note - Dr A, GP Physician - 2026-11-19T09:00:00")
                .contains("Pain better.").contains("Plan: Start diet");
        assertThat(notes.get(0).getEncounter()).isSameAs(e);
    }

    @Test
    void partnerFlagsAndAllergyTypes() {
        assertThat(PartnerVisitImporter.marker("NORMAL")).isEqualTo(com.dazzle.asklepios.domain.enumeration.diagnostictest.TestResultMarker.NORMAL_MARKER);
        assertThat(PartnerVisitImporter.marker("L")).isEqualTo(com.dazzle.asklepios.domain.enumeration.diagnostictest.TestResultMarker.LOWER_LIMIT);
        assertThat(PartnerVisitImporter.marker("Critical High")).isEqualTo(com.dazzle.asklepios.domain.enumeration.diagnostictest.TestResultMarker.CRITICAL_UPPER);
        assertThat(PartnerVisitImporter.marker("")).isNull();
        assertThat(PartnerVisitImporter.allergenName("Latex", null)).isEqualTo("Latex");
        assertThat(PartnerVisitImporter.allergenName("Latex", "Material")).isEqualTo("Latex (Material)");
    }

    @Test
    void prescriptionsMatchTheMedicineByGenericNameOrBrand() throws Exception {
        String file = """
                {"encounter": {"ENCOUNTER_ID": "E1", "ENCOUNTER_TYPE": "Inpatient", "DEPARTMENT": "GENERAL CLINIC",
                  "ENCOUNTER_START_TIME": "2026-11-18T14:07:32"},
                 "diagnoses": [{"ICD_CODE": "J02.9"}],
                 "prescriptions": [
                   {"PRESCRIPTION_ID": "PR-1", "PRESCRIBED_AT": "2026-12-02T18:55:46", "DRUG_NAME": "Amlor 5mg",
                    "GENERIC_NAME": "Amlodipine", "ROUTE": "ORAL", "FREQUENCY": "1 x Day", "DURATION": "30 Days",
                    "QUANTITY": 30.0, "isPRN": false, "INSTRUCTIONS": "Take 1 tablet daily", "PRESCRIBED_BY": "Dr A"},
                   {"PRESCRIPTION_ID": "PR-1", "DRUG_NAME": "Panadol 500mg Tab", "GENERIC_NAME": "acetaminophen x",
                    "FREQUENCY": "3 x Day", "isPRN": true},
                   {"PRESCRIPTION_ID": "PR-2", "DRUG_NAME": "drug0000", "GENERIC_NAME": "drug000"}]}
                """;

        PartnerVisitImporter.Imported done = importer.importVisit("E1", 1251L, file);

        List<com.dazzle.asklepios.domain.PatientPrescription> headers = of(com.dazzle.asklepios.domain.PatientPrescription.class);
        assertThat(headers).hasSize(1);   // PR-2 had nothing Ask knows
        assertThat(headers.get(0).getPrescriptionDate()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(headers.get(0).getStatus()).isEqualTo(com.dazzle.asklepios.domain.enumeration.PrescriptionStatus.SUBMITTED);
        List<com.dazzle.asklepios.domain.PatientPrescriptionMedication> meds =
                of(com.dazzle.asklepios.domain.PatientPrescriptionMedication.class);
        assertThat(meds).extracting(com.dazzle.asklepios.domain.PatientPrescriptionMedication::getActiveIngredientId)
                .containsExactly(5012L, 5199L);
        assertThat(meds.get(1).getMedicationsId()).isEqualTo(1L);   // matched by brand
        assertThat(meds.get(0).getIndicationIcd()).isEqualTo(4166L);   // the visit's primary diagnosis
        assertThat(meds.get(0).getIndicationUse()).isEqualTo("3117947628386395");
        assertThat(meds.get(0).getInstructions())
                .isEqualTo("Take 1 tablet daily. Route: ORAL. Frequency: 1 x Day. Duration: 30 Days");
        assertThat(meds.get(1).getInstructions()).isEqualTo("Frequency: 3 x Day (as needed)");
        assertThat(meds.get(0).getQuantity()).isEqualByComparingTo("30");
        assertThat(done.skipped()).containsExactly("prescription PR-2 'drug000': medicine not found in Ask");
    }

    @Test
    void noPrescriptionWithoutADiagnosisForItsIndication() throws Exception {
        PartnerVisitImporter.Imported done = importer.importVisit("E1", 1251L, """
                {"encounter": {"ENCOUNTER_ID": "E1", "ENCOUNTER_START_TIME": "2026-11-18T14:07:32"},
                 "prescriptions": [{"PRESCRIPTION_ID": "PR-1", "GENERIC_NAME": "Amlodipine"}]}
                """);

        assertThat(of(com.dazzle.asklepios.domain.PatientPrescription.class)).isEmpty();
        assertThat(done.skipped()).containsExactly("prescription PR-1 'Amlodipine': no diagnosis in Ask for its indication");
    }

    @Test
    @SuppressWarnings("unchecked")
    void historyGoesToThePatientsHistoryAsFreeTextOnce() throws Exception {
        String known = "Amlodipine 5 mg tablet - Dose 5 mg orally once daily";
        when(em.createQuery(anyString(), eq(Long.class))).thenAnswer(i -> {
            TypedQuery<Long> q = mock(TypedQuery.class);
            String[] text = new String[1];
            when(q.setParameter(anyString(), any())).thenAnswer(p -> {
                if ("t".equals(p.getArgument(0))) text[0] = p.getArgument(1);
                return q;
            });
            when(q.getSingleResult()).thenAnswer(r -> known.equals(text[0]) ? 1L : 0L);   // the patient has it already
            return q;
        });

        PartnerVisitImporter.Imported done = importer.importVisit("E1", 1247L, """
                {"encounter": {"ENCOUNTER_ID": "E1", "ENCOUNTER_START_TIME": "2026-11-18T14:07:32"},
                 "past_medical_history": [
                   {"CATEGORY": "Disease", "ITEM": "", "DETAILS": ""},
                   {"CATEGORY": "Disease", "ITEM": "Hypertension", "DETAILS": "since 2021"},
                   {"CATEGORY": "Family", "ITEM": "Diabetes", "DETAILS": "Father: type 2 diabetes", "DATE": "2026-11-18T14:14:15"},
                   {"CATEGORY": "Home / chronic medication", "ITEM": "Atorvastatin 20 mg tablet", "DETAILS": "once daily at night", "DATE": "2023-11-18T00:00:00"},
                   {"CATEGORY": "Home / chronic medication", "ITEM": "Amlodipine 5 mg tablet", "DETAILS": "Dose 5 mg orally once daily"},
                   {"CATEGORY": "Social", "ITEM": "Non-smoker, Alcohol: yes", "DETAILS": ""},
                   {"CATEGORY": "Vaccines", "ITEM": "Flu 2025", "DETAILS": ""}]}
                """);

        assertThat(of(com.dazzle.asklepios.domain.PatientProblem.class)).extracting(com.dazzle.asklepios.domain.PatientProblem::getFreeText)
                .containsExactly("Hypertension - since 2021");   // the empty line is left out
        com.dazzle.asklepios.domain.FamilyHistory family = of(com.dazzle.asklepios.domain.FamilyHistory.class).get(0);
        assertThat(family.getFreeText()).isEqualTo("Diabetes - Father: type 2 diabetes");
        assertThat(family.getPatientIsFree()).isTrue();
        List<com.dazzle.asklepios.domain.CurrentMedication> meds = of(com.dazzle.asklepios.domain.CurrentMedication.class);
        assertThat(meds).extracting(com.dazzle.asklepios.domain.CurrentMedication::getFreeText)
                .containsExactly("Atorvastatin 20 mg tablet - once daily at night");   // amlodipine is already there
        assertThat(meds.get(0).getStartDate()).isNotNull();
        assertThat(of(com.dazzle.asklepios.domain.SocialHistory.class)).extracting(com.dazzle.asklepios.domain.SocialHistory::getFreeText)
                .containsExactly("Non-smoker, Alcohol: yes");
        assertThat(done.skipped()).containsExactly("history 'Vaccines': no matching history in Ask");
    }

    @Test
    void historyCategories() {
        assertThat(PartnerVisitImporter.historyType("Surgical history")).isEqualTo(com.dazzle.asklepios.domain.SurgicalHistory.class);
        assertThat(PartnerVisitImporter.historyType("Previous hospitalizations")).isEqualTo(com.dazzle.asklepios.domain.Hospitalization.class);
        assertThat(PartnerVisitImporter.historyType("Disease")).isEqualTo(com.dazzle.asklepios.domain.PatientProblem.class);
        assertThat(PartnerVisitImporter.historyType("Other")).isNull();
    }

    @Test
    void inpatientDrugOrdersBecomeMedicationOrders() throws Exception {
        PartnerVisitImporter.Imported done = importer.importVisit("E08676", 1248L, """
                {"encounter": {"ENCOUNTER_ID": "E08676", "ENCOUNTER_TYPE": "Inpatient", "ENCOUNTER_START_TIME": "2026-09-03T20:32:58"},
                 "medication_orders": [
                   {"ORDER_DATETIME": "2026-09-05T07:00:00", "DRUG_NAME": "Panadol cold & flu", "GENERIC_NAME": "paracetamol 500 mg",
                    "DOSE": 2.0, "DOSE_UNIT": "Tabs/Caps", "ROUTE": "ORAL", "FREQUENCY": "Every 24 hours", "DURATION": "1 Day",
                    "TOTAL_UNITS": 2.0, "PRN_Indication": "", "IsHomeMedication": false, "ORDER_STATUS": "Waiting Sign",
                    "INSTRUCTIONS": "Give 2 Tabs/Caps ORAL STAT", "CANCEL_REASON": "", "ORDERED_BY": "System Administrator",
                    "TIMES_ADMINISTERED": 0},
                   {"ORDER_DATETIME": "2026-09-06T07:00:00", "DRUG_NAME": "Panadol 500mg Tab", "GENERIC_NAME": "paracetamol x",
                    "FREQUENCY": "Every 8 hours", "ORDER_STATUS": "Given", "TIMES_ADMINISTERED": 3},
                   {"DRUG_NAME": "Humulin R", "GENERIC_NAME": "Insuline", "FREQUENCY": "Every 8 hours", "TIMES_ADMINISTERED": 0},
                   {"GENERIC_NAME": "paracetamol", "CANCEL_REASON": "Duplicate order"}]}
                """);

        List<com.dazzle.asklepios.domain.UrgentCareMedicationOrder> orders = of(com.dazzle.asklepios.domain.UrgentCareMedicationOrder.class);
        assertThat(orders).hasSize(3);   // the insulin is not in Ask
        com.dazzle.asklepios.domain.UrgentCareMedicationOrder first = orders.get(0);
        assertThat(first.getActiveIngredientId()).isEqualTo(5199L);   // "paracetamol 500 mg" without its strength
        assertThat(first.getDose()).isEqualTo(2L);
        assertThat(first.getRoute()).isEqualTo("ORAL");
        assertThat(first.getFrequency()).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.ONCE_DAILY);
        assertThat(first.getStatus()).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedicationOrderStatus.NEW);
        assertThat(first.getSubmittedBy()).isEqualTo("System Administrator");
        assertThat(first.getInstructionText()).isEqualTo("Give 2 Tabs/Caps ORAL STAT. Dose: 2.0 Tabs/Caps. Route: ORAL."
                + " Frequency: Every 24 hours. Duration: 1 Day. Total: 2.0. Partner status: Waiting Sign");
        assertThat(first.getEncounter().getEncounterType()).isEqualTo(EncounterType.INPATIENT);
        assertThat(orders.get(1).getStatus()).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedicationOrderStatus.ADMINISTERED);
        assertThat(orders.get(1).getFrequency()).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.EVERY_8_HOURS);
        assertThat(orders.get(2).getStatus()).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedicationOrderStatus.CANCELLED);
        assertThat(orders.get(2).getCancellationReason()).isEqualTo("Duplicate order");
        assertThat(done.skipped()).containsExactly("medication order 'Insuline': medicine not found in Ask");
    }

    @Test
    void genericNamesAndFrequencies() {
        assertThat(PartnerVisitImporter.genericNames("Paracetamol  500 mg")).containsExactly("paracetamol 500 mg", "paracetamol");
        assertThat(PartnerVisitImporter.genericNames("amoxicillin 250mg/5ml susp")).containsExactly("amoxicillin 250mg/5ml susp", "amoxicillin");
        assertThat(PartnerVisitImporter.genericNames("Insulin glargine")).containsExactly("insulin glargine");
        assertThat(PartnerVisitImporter.genericNames(" ")).isEmpty();
        assertThat(PartnerVisitImporter.frequency("STAT", null)).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.STAT);
        assertThat(PartnerVisitImporter.frequency("Every 12 hours", null)).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.EVERY_12_HOURS);
        assertThat(PartnerVisitImporter.frequency("3 x Day", null)).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.THREE_TIMES_DAILY);
        assertThat(PartnerVisitImporter.frequency("", "pain")).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.AS_NEEDED);
        assertThat(PartnerVisitImporter.frequency("Every 36 hours", null)).isEqualTo(com.dazzle.asklepios.domain.enumeration.MedFrequency.OTHER);
    }

    @Test
    void aPrescriptionWithoutAKnownDiagnosisTakesTheFallbackIndication() throws Exception {
        properties.setInboundFallbackIcdCodes("Q99.9, J02.9");   // the first one Ask does not have

        PartnerVisitImporter.Imported done = importer.importVisit("E1", 1251L, """
                {"encounter": {"ENCOUNTER_ID": "E1", "ENCOUNTER_START_TIME": "2026-11-18T14:07:32"},
                 "diagnoses": [{"ICD_CODE": "R42"}],
                 "prescriptions": [{"PRESCRIPTION_ID": "PR-1", "GENERIC_NAME": "Amlodipine", "DRUG_NAME": "Amlor"}]}
                """);

        com.dazzle.asklepios.domain.PatientPrescriptionMedication med =
                of(com.dazzle.asklepios.domain.PatientPrescriptionMedication.class).get(0);
        assertThat(med.getIndicationIcd()).isEqualTo(4166L);   // J02.9
        assertThat(med.getNotes()).contains("Indication not given");
        assertThat(done.skipped()).containsExactly("diagnosis R42: ICD code not in Ask");
    }
}
