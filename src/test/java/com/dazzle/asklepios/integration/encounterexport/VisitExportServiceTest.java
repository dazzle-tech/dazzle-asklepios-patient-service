package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.domain.PatientEncounterDelivery;
import com.dazzle.asklepios.domain.PatientEncounterExport;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.dazzle.asklepios.repository.PatientEncounterDeliveryRepository;
import com.dazzle.asklepios.repository.PatientEncounterExportRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VisitExportServiceTest {

    @TempDir
    Path folder;

    private final PartnerProperties properties = new PartnerProperties();
    private final EncounterExportBuilder builder = mock(EncounterExportBuilder.class);
    private final PatientEncounterExportRepository exports = mock(PatientEncounterExportRepository.class);
    private final PatientEncounterDeliveryRepository deliveries = mock(PatientEncounterDeliveryRepository.class);
    private final PatientPartnerLinkRepository links = mock(PatientPartnerLinkRepository.class);
    private final PatientEncounterRepository encounters = mock(PatientEncounterRepository.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Map<Long, PatientEncounterExport> visits = new HashMap<>();
    private final List<PatientEncounterDelivery> rows = new ArrayList<>();
    private final AtomicLong seq = new AtomicLong();
    private final FakeEndpoint endpoint = new FakeEndpoint();
    private VisitExportService service;
    private String chiefComplaint = "fever";

    /** A second channel, as a partner endpoint would be: no patient id needed, fails while told to. */
    static class FakeEndpoint implements VisitDeliveryChannel {
        boolean on = false;
        boolean failing = false;
        final List<Map<String, Object>> received = new ArrayList<>();

        public String name() { return "ENDPOINT"; }
        public boolean isOn() { return on; }
        public boolean needsPartnerPatientId() { return false; }
        public Delivered deliver(Map<String, Object> message, Long askId, String partnerId, Long encounterId) {
            if (failing) throw new IllegalStateException("HTTP 503");
            received.add(message);
            return new Delivered("endpoint", "{\"success\":true}");
        }
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties.setVisitFolder(folder.toString());
        when(exports.findByEncounterId(any())).thenAnswer(i -> Optional.ofNullable(visits.get(i.<Long>getArgument(0))));
        when(exports.save(any())).thenAnswer(i -> {
            PatientEncounterExport row = i.getArgument(0);
            visits.put(row.getEncounterId(), row);
            return row;
        });
        when(exports.nextChangeSeq()).thenAnswer(i -> seq.incrementAndGet());
        when(exports.findByChangeSeqGreaterThanOrderByChangeSeqAsc(anyLong(), any(Pageable.class))).thenAnswer(i -> {
            long after = i.getArgument(0);
            int size = i.<Pageable>getArgument(1).getPageSize();
            return visits.values().stream().filter(v -> v.getChangeSeq() > after)
                    .sorted(Comparator.comparing(PatientEncounterExport::getChangeSeq)).limit(size).toList();
        });
        when(deliveries.findByEncounterIdAndChannel(any(), anyString())).thenAnswer(i -> rows.stream()
                .filter(r -> r.getEncounterId().equals(i.getArgument(0)) && r.getChannel().equals(i.getArgument(1))).findFirst());
        when(deliveries.findByEncounterId(any())).thenAnswer(i -> rows.stream()
                .filter(r -> r.getEncounterId().equals(i.getArgument(0))).toList());
        when(deliveries.findPendingEncounterIds(anyString(), org.mockito.ArgumentMatchers.anyInt())).thenAnswer(i -> rows.stream()
                .filter(r -> r.getChannel().equals(i.getArgument(0)) && PatientEncounterDelivery.PENDING.equals(r.getStatus())
                        && r.getAttempts() < i.<Integer>getArgument(1))
                .map(PatientEncounterDelivery::getEncounterId).toList());
        when(deliveries.save(any())).thenAnswer(i -> {
            PatientEncounterDelivery row = i.getArgument(0);
            if (!rows.contains(row)) rows.add(row);
            return row;
        });
        when(links.findByPatientId(any())).thenReturn(Optional.empty());
        when(builder.build(20L)).thenAnswer(i -> message());

        ObjectProvider<TaskExecutor> executor = mock(ObjectProvider.class);
        when(executor.getIfAvailable(any())).thenReturn(Runnable::run);
        service = new VisitExportService(properties, builder, exports, deliveries, links, encounters,
                List.of(new FolderVisitChannel(properties, json), endpoint), json,
                mock(PlatformTransactionManager.class), executor);
    }

    private Map<String, Object> message() {
        Map<String, Object> patient = new LinkedHashMap<>();
        patient.put("id", "1014");
        patient.put("askPatientId", 1014L);
        patient.put("targetPatientId", null);
        Map<String, Object> encounter = new LinkedHashMap<>();
        encounter.put("id", 20L);
        encounter.put("encounterNumber", "E00020");
        encounter.put("chiefComplaint", chiefComplaint);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("messageType", "ENCOUNTER_CLOSED");
        m.put("patient", patient);
        m.put("encounter", encounter);
        m.put("clinical", Map.of("diagnoses", List.of()));
        return m;
    }

    private void linkPatient() {
        when(links.findByPatientId(1014L)).thenReturn(Optional.of(
                PatientPartnerLink.builder().patientId(1014L).partnerPatientId("88231").build()));
    }

    private Path visitFile() {
        return folder.resolve("1014").resolve("1014#88231#E00020.json");
    }

    private PatientEncounterDelivery row(String channel) {
        return rows.stream().filter(r -> r.getChannel().equals(channel)).findFirst().orElse(null);
    }

    // ---- folder channel ----------------------------------------------------------------------------

    @Test
    void writesTheVisitToThePatientsFolder() throws Exception {
        linkPatient();

        service.visitClosed(20L);

        assertThat(visitFile()).exists();
        JsonNode file = json.readTree(Files.readString(visitFile()));
        assertThat(file.path("patient").path("id").asText()).isEqualTo("1014_88231");
        assertThat(file.path("patient").path("targetPatientId").asText()).isEqualTo("88231");
        assertThat(file.path("encounter").path("chiefComplaint").asText()).isEqualTo("fever");
        PatientEncounterDelivery folderRow = row(FolderVisitChannel.NAME);
        assertThat(folderRow.getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
        assertThat(folderRow.getLocation()).isEqualTo(visitFile().toString());
        assertThat(Files.list(visitFile().getParent())).hasSize(1);   // no temp file left behind
    }

    @Test
    void waitsForThePartnerIdThenWritesOnTheNextRun() {
        service.visitClosed(20L);

        PatientEncounterDelivery folderRow = row(FolderVisitChannel.NAME);
        assertThat(folderRow.getStatus()).isEqualTo(PatientEncounterDelivery.PENDING);
        assertThat(folderRow.getLastError()).isEqualTo(VisitExportService.WAITING_FOR_PARTNER_ID);
        assertThat(folderRow.getAttempts()).isZero();
        assertThat(visits.get(20L).getPayload()).contains("E00020");
        assertThat(Files.exists(folder.resolve("1014"))).isFalse();

        linkPatient();
        service.deliverPending();

        assertThat(visitFile()).exists();
        assertThat(row(FolderVisitChannel.NAME).getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
    }

    @Test
    void closingTheVisitAgainRewritesTheFile() throws Exception {
        linkPatient();
        service.visitClosed(20L);

        chiefComplaint = "fever and cough";   // changed in an amendment
        service.visitClosed(20L);

        assertThat(json.readTree(Files.readString(visitFile())).path("encounter").path("chiefComplaint").asText())
                .isEqualTo("fever and cough");
        assertThat(visits).hasSize(1);
        assertThat(visits.get(20L).getChangeSeq()).isEqualTo(2L);
    }

    @Test
    void aFailedWriteStaysPendingWithItsError() throws Exception {
        linkPatient();
        Files.writeString(folder.resolve("1014"), "a file where the folder should be");

        service.visitClosed(20L);

        PatientEncounterDelivery folderRow = row(FolderVisitChannel.NAME);
        assertThat(folderRow.getStatus()).isEqualTo(PatientEncounterDelivery.PENDING);
        assertThat(folderRow.getAttempts()).isEqualTo(1);
        assertThat(folderRow.getLastError()).isNotBlank();
    }

    @Test
    void nothingIsKeptWhileRecordingIsOffAndNoChannelIsOn() {
        properties.setVisitFolder("");

        service.visitClosed(20L);
        service.deliverPending();

        assertThat(visits).isEmpty();
        assertThat(rows).isEmpty();
        verify(builder, never()).build(any());
    }

    @Test
    void folderAndFileNamesCannotLeaveTheMainFolder() {
        assertThat(FolderVisitChannel.safe("../../etc/passwd")).isEqualTo("______etc_passwd");
        assertThat(FolderVisitChannel.fileName("1014", "88/231", "E00020")).isEqualTo("1014#88_231#E00020.json");
    }

    // ---- several channels --------------------------------------------------------------------------

    @Test
    void eachChannelHasItsOwnStatusAndRetries() {
        linkPatient();
        endpoint.on = true;
        endpoint.failing = true;

        service.visitClosed(20L);

        assertThat(row(FolderVisitChannel.NAME).getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
        assertThat(row("ENDPOINT").getStatus()).isEqualTo(PatientEncounterDelivery.PENDING);
        assertThat(row("ENDPOINT").getLastError()).contains("HTTP 503");

        endpoint.failing = false;
        service.deliverPending();

        assertThat(row("ENDPOINT").getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
        assertThat(row("ENDPOINT").getLastResponse()).isEqualTo("{\"success\":true}");
        assertThat(endpoint.received).hasSize(1);
        assertThat(Files.exists(visitFile())).isTrue();
    }

    @Test
    void aChannelThatDoesNotNeedThePartnerIdDoesNotWaitForIt() {
        endpoint.on = true;

        service.visitClosed(20L);

        assertThat(row("ENDPOINT").getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
        assertThat(row(FolderVisitChannel.NAME).getLastError()).isEqualTo(VisitExportService.WAITING_FOR_PARTNER_ID);
        assertThat(endpoint.received.get(0)).extractingByKey("patient").extracting("id").isEqualTo("1014");
    }

    // ---- pull ---------------------------------------------------------------------------------------

    @Test
    void pullingWithoutAnyChannelKeepsTheVisits() {
        properties.setVisitFolder("");
        properties.setVisitRecord(true);
        linkPatient();

        service.visitClosed(20L);

        assertThat(rows).isEmpty();   // nothing to push
        List<VisitExportService.PulledVisit> page = service.visitsAfter(0, 50);
        assertThat(page).hasSize(1);
        assertThat(page.get(0).changeSeq()).isEqualTo(1L);
        assertThat(page.get(0).partnerPatientId()).isEqualTo("88231");
        assertThat(page.get(0).message()).extractingByKey("patient").extracting("id").isEqualTo("1014_88231");
        assertThat(service.visitsAfter(1, 50)).isEmpty();
    }

    @Test
    void aVisitClosedAgainComesAgainAndOldConfirmationsDoNotCount() {
        properties.setVisitRecord(true);
        properties.setVisitFolder("");
        service.visitClosed(20L);
        assertThat(service.acknowledge(20L, "apex job", 1L)).isTrue();
        assertThat(row("PULL:apex_job").getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);

        service.visitClosed(20L);   // amendment

        assertThat(row("PULL:apex_job").getStatus()).isEqualTo(PatientEncounterDelivery.PENDING);
        assertThat(service.visitsAfter(1, 50)).extracting(VisitExportService.PulledVisit::changeSeq).containsExactly(2L);
        service.acknowledge(20L, "apex job", 1L);   // late confirmation of the old version
        assertThat(row("PULL:apex_job").getStatus()).isEqualTo(PatientEncounterDelivery.PENDING);
        service.acknowledge(20L, "apex job", 2L);
        assertThat(row("PULL:apex_job").getStatus()).isEqualTo(PatientEncounterDelivery.DELIVERED);
        assertThat(service.acknowledge(99L, "apex job", null)).isFalse();
    }

    @Test
    void anErrorShowsWhatReallyHappened() {
        Exception wrapped = new org.springframework.web.client.RestClientException(
                "Error while extracting response for type [byte[]]", new java.net.SocketTimeoutException("Read timed out"));
        assertThat(VisitExportService.describe(wrapped))
                .isEqualTo("RestClientException: Error while extracting response for type [byte[]]"
                        + " <- SocketTimeoutException: Read timed out");
        assertThat(VisitExportService.describe(new IllegalStateException("plain"))).isEqualTo("IllegalStateException: plain");
    }
}
