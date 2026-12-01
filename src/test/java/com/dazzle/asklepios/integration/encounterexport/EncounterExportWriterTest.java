package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.domain.PatientEncounterExport;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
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
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EncounterExportWriterTest {

    @TempDir
    Path folder;

    private final PartnerProperties properties = new PartnerProperties();
    private final EncounterExportBuilder builder = mock(EncounterExportBuilder.class);
    private final PatientEncounterExportRepository exports = mock(PatientEncounterExportRepository.class);
    private final PatientPartnerLinkRepository links = mock(PatientPartnerLinkRepository.class);
    private final PatientEncounterRepository encounters = mock(PatientEncounterRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final Map<Long, PatientEncounterExport> rows = new HashMap<>();
    private EncounterExportWriter writer;
    private String chiefComplaint = "fever";

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties.setVisitFolder(folder.toString());
        when(exports.findByEncounterId(any())).thenAnswer(i -> Optional.ofNullable(rows.get(i.<Long>getArgument(0))));
        when(exports.save(any())).thenAnswer(i -> {
            PatientEncounterExport row = i.getArgument(0);
            rows.put(row.getEncounterId(), row);
            return row;
        });
        when(exports.findPendingEncounterIds()).thenAnswer(i -> rows.values().stream()
                .filter(r -> PatientEncounterExport.PENDING.equals(r.getStatus()))
                .map(PatientEncounterExport::getEncounterId).toList());
        when(links.findByPatientId(any())).thenReturn(Optional.empty());
        when(builder.build(20L)).thenAnswer(i -> message());

        ObjectProvider<TaskExecutor> executor = mock(ObjectProvider.class);
        when(executor.getIfAvailable(any())).thenReturn(Runnable::run);
        writer = new EncounterExportWriter(properties, builder, exports, links, encounters, json,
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

    @Test
    void writesTheVisitToThePatientsFolder() throws Exception {
        linkPatient();

        writer.visitClosed(20L);

        assertThat(visitFile()).exists();
        JsonNode file = json.readTree(Files.readString(visitFile()));
        assertThat(file.path("patient").path("id").asText()).isEqualTo("1014_88231");
        assertThat(file.path("patient").path("targetPatientId").asText()).isEqualTo("88231");
        assertThat(file.path("encounter").path("chiefComplaint").asText()).isEqualTo("fever");
        PatientEncounterExport row = rows.get(20L);
        assertThat(row.getStatus()).isEqualTo(PatientEncounterExport.WRITTEN);
        assertThat(row.getFilePath()).isEqualTo(visitFile().toString());
        assertThat(Files.list(visitFile().getParent())).hasSize(1);   // no temp file left behind
    }

    @Test
    void waitsForThePartnerIdThenWritesOnTheNextRun() {
        writer.visitClosed(20L);

        PatientEncounterExport row = rows.get(20L);
        assertThat(row.getStatus()).isEqualTo(PatientEncounterExport.PENDING);
        assertThat(row.getLastError()).isEqualTo(EncounterExportWriter.WAITING_FOR_PARTNER_ID);
        assertThat(row.getAttempts()).isZero();
        assertThat(row.getPayload()).contains("E00020");
        assertThat(Files.exists(folder.resolve("1014"))).isFalse();

        linkPatient();
        writer.writePending();

        assertThat(visitFile()).exists();
        assertThat(rows.get(20L).getStatus()).isEqualTo(PatientEncounterExport.WRITTEN);
    }

    @Test
    void closingTheVisitAgainRewritesTheFile() throws Exception {
        linkPatient();
        writer.visitClosed(20L);

        chiefComplaint = "fever and cough";   // changed in an amendment
        writer.visitClosed(20L);

        assertThat(json.readTree(Files.readString(visitFile())).path("encounter").path("chiefComplaint").asText())
                .isEqualTo("fever and cough");
        assertThat(rows).hasSize(1);
    }

    @Test
    void aFailedWriteStaysPendingWithItsError() throws Exception {
        linkPatient();
        Files.writeString(folder.resolve("1014"), "a file where the folder should be");

        writer.visitClosed(20L);

        PatientEncounterExport row = rows.get(20L);
        assertThat(row.getStatus()).isEqualTo(PatientEncounterExport.PENDING);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getLastError()).isNotBlank();
    }

    @Test
    void nothingHappensWhileNoFolderIsSet() {
        properties.setVisitFolder("");

        writer.visitClosed(20L);
        writer.writePending();

        assertThat(rows).isEmpty();
        verify(builder, never()).build(any());
    }

    @Test
    void folderAndFileNamesCannotLeaveTheMainFolder() {
        assertThat(EncounterExportWriter.safe("../../etc/passwd")).isEqualTo("______etc_passwd");
        assertThat(EncounterExportWriter.fileName("1014", "88/231", "E00020")).isEqualTo("1014#88_231#E00020.json");
    }
}
