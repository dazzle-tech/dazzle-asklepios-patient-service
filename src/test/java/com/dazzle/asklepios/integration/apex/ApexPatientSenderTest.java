package com.dazzle.asklepios.integration.apex;

import com.dazzle.asklepios.domain.ApLovValue;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.domain.enumeration.DocumentType;
import com.dazzle.asklepios.domain.enumeration.Gender;
import com.dazzle.asklepios.repository.ApLovValueRepository;
import com.dazzle.asklepios.repository.PatientDocumentRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskExecutor;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Sends to a small local HTTP server standing in for Apex. */
class ApexPatientSenderTest {

    private HttpServer apex;
    private final List<String> bodies = new ArrayList<>();
    private final List<String> apiKeys = new ArrayList<>();
    private int answerStatus = 201;

    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientDocumentRepository documents = mock(PatientDocumentRepository.class);
    private final ApLovValueRepository lovValues = mock(ApLovValueRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private ApexProperties properties;
    private ApexPatientSender sender;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        apex = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        apex.createContext("/apex/api/patients", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            apiKeys.add(exchange.getRequestHeaders().getFirst("X-Api-Key"));
            byte[] answer = "{\"status\":\"REGISTERED\",\"apexMrn\":\"APX-000001\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answerStatus, answer.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        apex.start();

        properties = new ApexProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + apex.getAddress().getPort() + "/apex/");
        properties.setApiKey("test-key");
        properties.setFacilityName("Test clinics");

        ObjectProvider<TaskExecutor> executor = mock(ObjectProvider.class);
        when(executor.getIfAvailable(any())).thenReturn(Runnable::run);   // send on the calling thread in tests

        ApLovValue saudi = new ApLovValue();
        saudi.setKey("lov-sa");
        saudi.setValueCode("SAU");
        saudi.setLovDisplayVale("Saudi Arabia");
        when(lovValues.findByKeyIn(any())).thenReturn(List.of(saudi));

        sender = new ApexPatientSender(properties, new ApexPatientMessageBuilder(properties, lovValues), patients,
                documents, json, executor, RestClient.builder());
    }

    @AfterEach
    void tearDown() {
        apex.stop(0);
    }

    private Patient patient(boolean unknown) {
        Patient p = Patient.builder()
                .id(50001L)
                .medicalRecordNumber("P000150")
                .firstName("Mohammed").secondName("Fahad").thirdName("Saleh").lastName("Al-Qahtani")
                .firstNameSecondaryLang("محمد").lastNameSecondaryLang("القحطاني")
                .sexAtBirth(Gender.MALE)
                .dateOfBirth(LocalDate.of(1988, 4, 12))
                .primaryMobileNumber("0555123456")
                .email("mohammed@demo.example")
                .nationality("lov-sa")
                .isCitizen(true)
                .isUnknown(unknown)
                .build();
        when(patients.findById(50001L)).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    void sendsTheContractMessageWithTheApiKey() throws Exception {
        Patient p = patient(false);
        when(documents.findFirstByPatient_IdAndIsPrimaryTrue(50001L)).thenReturn(Optional.of(
                PatientDocument.builder().patient(p).type(DocumentType.NATIONAL_ID).number("1000000001").countryId(1L).build()));

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        assertThat(bodies).hasSize(1);
        assertThat(apiKeys).containsExactly("test-key");
        JsonNode m = json.readTree(bodies.get(0));
        assertThat(m.path("messageType").asText()).isEqualTo("PATIENT_REGISTERED");
        assertThat(m.path("version").asText()).isEqualTo("1.0");
        assertThat(m.path("source").path("system").asText()).isEqualTo("ASK");
        JsonNode pt = m.path("patient");
        assertThat(pt.path("id").asLong()).isEqualTo(50001L);
        assertThat(pt.path("mrn").asText()).isEqualTo("P000150");
        assertThat(pt.path("name").path("last").asText()).isEqualTo("Al-Qahtani");
        assertThat(pt.path("nameAr").path("first").asText()).isEqualTo("محمد");
        assertThat(pt.path("gender").asText()).isEqualTo("MALE");
        assertThat(pt.path("dateOfBirth").asText()).isEqualTo("1988-04-12");
        assertThat(pt.path("contact").path("primaryMobile").asText()).isEqualTo("+966555123456");
        assertThat(pt.path("primaryDocument").path("type").asText()).isEqualTo("NATIONAL_ID");
        assertThat(pt.path("primaryDocument").path("number").asText()).isEqualTo("1000000001");
        assertThat(pt.path("isCitizen").asBoolean()).isTrue();
        assertThat(pt.path("nationality").path("code").asText()).isEqualTo("SAU");
        assertThat(pt.path("nationality").path("display").asText()).isEqualTo("Saudi Arabia");
    }

    @Test
    void sendsWithoutDocumentWhenNoneIsSavedYet() throws Exception {
        patient(false);
        when(documents.findFirstByPatient_IdAndIsPrimaryTrue(50001L)).thenReturn(Optional.empty());

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        assertThat(bodies).hasSize(1);
        assertThat(json.readTree(bodies.get(0)).path("patient").path("primaryDocument").isNull()).isTrue();
    }

    @Test
    void sendsNothingWhenSwitchedOffOrForUnknownPatients() {
        patient(true);
        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));   // unknown patient
        properties.setEnabled(false);
        patient(false);
        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));   // switched off

        assertThat(bodies).isEmpty();
    }

    @Test
    void apexErrorsNeverReachTheRegistration() {
        patient(false);
        when(documents.findFirstByPatient_IdAndIsPrimaryTrue(50001L)).thenReturn(Optional.empty());

        answerStatus = 500;
        assertThatCode(() -> sender.onPatientRegistered(new PatientRegisteredEvent(50001L))).doesNotThrowAnyException();

        apex.stop(0);   // Apex down
        assertThatCode(() -> sender.onPatientRegistered(new PatientRegisteredEvent(50001L))).doesNotThrowAnyException();
    }

    @Test
    void localMobileNumbersBecomeInternational() {
        assertThat(ApexPatientMessageBuilder.international("0555123456")).isEqualTo("+966555123456");
        assertThat(ApexPatientMessageBuilder.international("+966555123456")).isEqualTo("+966555123456");
        assertThat(ApexPatientMessageBuilder.international(" ")).isNull();
    }
}
