package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.PartnerInboundVisit;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.repository.PartnerInboundVisitRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PartnerInboundVisitServiceTest {

    private final PartnerInboundVisitRepository visits = mock(PartnerInboundVisitRepository.class);
    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientPartnerLinkRepository links = mock(PatientPartnerLinkRepository.class);
    private final Map<String, PartnerInboundVisit> rows = new HashMap<>();
    private final PartnerVisitImporter importer = mock(PartnerVisitImporter.class);
    private final PartnerProperties properties = new PartnerProperties();
    private final PartnerInboundVisitService service =
            new PartnerInboundVisitService(visits, patients, links, new ObjectMapper(), importer, properties);

    @BeforeEach
    void setUp() {
        when(visits.findByPartnerEncounterId(anyString()))
                .thenAnswer(i -> Optional.ofNullable(rows.get(i.<String>getArgument(0))));
        when(visits.saveAndFlush(any())).thenAnswer(i -> {
            PartnerInboundVisit v = i.getArgument(0);
            rows.put(v.getPartnerEncounterId(), v);
            return v;
        });
        when(links.findFirstByPartnerPatientIdOrderByIdDesc(anyString())).thenReturn(Optional.empty());
        when(links.findFirstByPartnerPatientIdOrderByIdDesc("1000002663")).thenReturn(Optional.of(
                PatientPartnerLink.builder().patientId(1251L).partnerPatientId("1000002663").build()));
        when(patients.existsById(anyLong())).thenReturn(false);
        when(patients.existsById(1251L)).thenReturn(true);
    }

    @Test
    void keepsTheVisitAsReceivedForTheLinkedPatient() {
        PartnerInboundVisitService.Answer a = service.receive(
                "{\"encounterId\":\"V-1001\",\"patientId\":\"1000002663\",\"visit\":{\"diagnoses\":[{\"code\":\"J06.9\"}]}}");

        assertThat(a.status()).isEqualTo(200);
        assertThat(a.body()).containsEntry("success", true).containsEntry("patientId", 1251L).containsEntry("version", 1);
        PartnerInboundVisit row = rows.get("V-1001");
        assertThat(row.getPatientId()).isEqualTo(1251L);
        assertThat(row.getPartnerPatientId()).isEqualTo("1000002663");
        assertThat(row.getPayload()).isEqualTo("{\"diagnoses\":[{\"code\":\"J06.9\"}]}");
        assertThat(row.getStatus()).isEqualTo(PartnerInboundVisit.RECEIVED);
    }

    @Test
    void theSameVisitSentAgainReplacesItAndCountsUp() {
        service.receive("{\"encounterId\":\"V-1001\",\"patientId\":\"1000002663\",\"visit\":{\"a\":1}}");
        rows.get("V-1001").setStatus(PartnerInboundVisit.PROCESSED);

        PartnerInboundVisitService.Answer a =
                service.receive("{\"encounter_id\":\"V-1001\",\"patient_id\":\"1000002663\",\"json\":{\"a\":2}}");

        assertThat(a.body()).containsEntry("version", 2);
        assertThat(rows).hasSize(1);
        assertThat(rows.get("V-1001").getPayload()).isEqualTo("{\"a\":2}");
        assertThat(rows.get("V-1001").getStatus()).isEqualTo(PartnerInboundVisit.RECEIVED);
    }

    @Test
    void findsTheAskPatientFromEveryIdForm() {
        assertThat(service.askPatient("1000002663")).isEqualTo(1251L);   // partner id
        assertThat(service.askPatient("1251_1000002663")).isEqualTo(1251L);   // askId_partnerId
        assertThat(service.askPatient("1251")).isEqualTo(1251L);   // Ask id
        assertThat(service.askPatient("77777")).isNull();
        assertThat(service.askPatient("ABC-9")).isNull();
    }

    @Test
    void anUnknownPatientIsStillKept() {
        PartnerInboundVisitService.Answer a =
                service.receive("{\"encounterId\":\"V-2\",\"patientId\":\"99999999\",\"visit\":{}}");

        assertThat(a.status()).isEqualTo(200);
        assertThat(a.body()).containsEntry("message", "Received; patient not found in Ask.");
        assertThat(rows.get("V-2").getPatientId()).isNull();
    }

    @Test
    void rejectsWhatIsMissingOrNotJson() {
        assertThat(service.receive("").status()).isEqualTo(400);
        assertThat(service.receive("not json").status()).isEqualTo(400);
        assertThat(service.receive("[1,2]").status()).isEqualTo(400);
        assertThat(service.receive("{\"patientId\":\"1\",\"visit\":{}}").status()).isEqualTo(400);
        assertThat(service.receive("{\"encounterId\":\"V\",\"visit\":{}}").status()).isEqualTo(400);
        PartnerInboundVisitService.Answer noVisit = service.receive("{\"encounterId\":\"V\",\"patientId\":\"1\"}");
        assertThat(noVisit.status()).isEqualTo(400);
        assertThat(noVisit.body()).containsEntry("success", false).containsEntry("encounterId", "V");
        assertThat(rows).isEmpty();
    }

    private static String sampleFile() throws Exception {
        try (var in = PartnerInboundVisitServiceTest.class.getResourceAsStream("/partner/partner-visit-sample.json")) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test
    void takesThePartnersVisitFileAsItIsAndReadsTheIdsFromIt() throws Exception {
        String file = sampleFile();

        PartnerInboundVisitService.Answer a = service.receive(file);

        assertThat(a.status()).isEqualTo(200);
        assertThat(a.body()).containsEntry("encounterId", "E90001").containsEntry("version", 1);
        PartnerInboundVisit row = rows.get("E90001");
        assertThat(row.getPartnerPatientId()).isEqualTo("1000009999");
        assertThat(row.getPatientId()).isNull();   // not linked in Ask
        assertThat(new ObjectMapper().readTree(row.getPayload())).isEqualTo(new ObjectMapper().readTree(file));
    }

    @Test
    void askPatientIdFromTheFileNameOrQueryWins() throws Exception {
        PartnerInboundVisitService.Answer a = service.receive(sampleFile(), null, null, "1251");

        assertThat(a.body()).containsEntry("patientId", 1251L);
        assertThat(rows.get("E90001").getPatientId()).isEqualTo(1251L);
    }

    @Test
    void idsGivenBesideTheBodyAreUsed() {
        PartnerInboundVisitService.Answer a =
                service.receive("{\"encounter\":{\"STATUS\":\"Open\"}}", "E5", "1000002663", null);

        assertThat(a.status()).isEqualTo(200);
        assertThat(rows.get("E5").getPatientId()).isEqualTo(1251L);
    }

    @Test
    void becomesAnAskVisitWhenSwitchedOn() throws Exception {
        properties.setInboundCreateVisits(true);
        when(importer.importVisit(org.mockito.ArgumentMatchers.eq("E90001"), org.mockito.ArgumentMatchers.eq(1251L), anyString()))
                .thenReturn(new PartnerVisitImporter.Imported(55L, "E00255", java.util.List.of("vital_signs[1]: no blood pressure or temperature")));

        PartnerInboundVisitService.Answer a = service.receive(sampleFile(), null, null, "1251");

        assertThat(a.body()).containsEntry("askEncounterId", 55L).containsEntry("askEncounterNumber", "E00255");
        PartnerInboundVisit row = rows.get("E90001");
        assertThat(row.getStatus()).isEqualTo(PartnerInboundVisit.PROCESSED);
        assertThat(row.getEncounterId()).isEqualTo(55L);
        assertThat(row.getError()).contains("no blood pressure");
    }

    @Test
    void aVisitThatCannotBeMadeIsStillKeptAsFailed() throws Exception {
        properties.setInboundCreateVisits(true);
        when(importer.importVisit(anyString(), any(), anyString())).thenThrow(new IllegalStateException("department 'X' is not mapped"));

        PartnerInboundVisitService.Answer a = service.receive(sampleFile(), null, null, "1251");

        assertThat(a.status()).isEqualTo(200);
        assertThat((String) a.body().get("message")).contains("not added as an Ask visit");
        assertThat(rows.get("E90001").getStatus()).isEqualTo(PartnerInboundVisit.FAILED);
        assertThat(rows.get("E90001").getError()).contains("not mapped");
    }

    @Test
    void anUnknownPatientIsNotTurnedIntoAVisit() throws Exception {
        properties.setInboundCreateVisits(true);

        service.receive(sampleFile());

        org.mockito.Mockito.verifyNoInteractions(importer);
        assertThat(rows.get("E90001").getStatus()).isEqualTo(PartnerInboundVisit.RECEIVED);
    }
}
