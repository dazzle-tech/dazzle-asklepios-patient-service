package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.client.setup.FacilityClient;
import com.dazzle.asklepios.client.setup.dto.CountryDTO;
import com.dazzle.asklepios.domain.Address;
import com.dazzle.asklepios.domain.AddressLocation;
import com.dazzle.asklepios.domain.ApLovValue;
import com.dazzle.asklepios.domain.NextOfKin;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.domain.PatientPartnerOutbox;
import com.dazzle.asklepios.domain.enumeration.BloodGroup;
import com.dazzle.asklepios.domain.enumeration.CountryName;
import com.dazzle.asklepios.domain.enumeration.DocumentType;
import com.dazzle.asklepios.domain.enumeration.Gender;
import com.dazzle.asklepios.domain.enumeration.RelationType;
import com.dazzle.asklepios.repository.AddressRepository;
import com.dazzle.asklepios.repository.ApLovValueRepository;
import com.dazzle.asklepios.repository.NextOfKinRepository;
import com.dazzle.asklepios.repository.PatientDocumentRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.dazzle.asklepios.repository.PatientPartnerOutboxRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.service.helper.CountryHelper;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Sends to a small local HTTP server standing in for the partner. */
class PartnerPatientSenderTest {

    private HttpServer partner;
    private final List<String> bodies = new CopyOnWriteArrayList<>();   // written by the server thread
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();
    private final List<String> logins = new CopyOnWriteArrayList<>();
    /** The token the stand-in accepts right now; null = it accepts none (forces a new login). */
    private volatile String validToken;
    private int answerStatus = 200;
    private String answerBody = """
            {"success":true,"resultCode":0,"message":"Patient registered successfully.",
             "patientId":"1000002648","registrationNumber":"202404127","sourcePatientId":50001,"sourceMrn":"P000150"}""";

    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientDocumentRepository documents = mock(PatientDocumentRepository.class);
    private final ApLovValueRepository lovValues = mock(ApLovValueRepository.class);
    private final PatientPartnerLinkRepository links = mock(PatientPartnerLinkRepository.class);
    private final AddressRepository addresses = mock(AddressRepository.class);
    private final PatientPartnerOutboxRepository outbox = mock(PatientPartnerOutboxRepository.class);
    private final Map<Long, PatientPartnerOutbox> outboxRows = new java.util.concurrent.ConcurrentHashMap<>();
    private final NextOfKinRepository kin = mock(NextOfKinRepository.class);
    private final CountryHelper countries = mock(CountryHelper.class);
    private final FacilityClient facilities = mock(FacilityClient.class);
    private final PatientInsuranceRepository insurances = mock(PatientInsuranceRepository.class);
    private final Map<Long, PatientPartnerLink> savedLinks = new HashMap<>();
    private final ObjectMapper json = new ObjectMapper();
    private PartnerProperties properties;
    private PartnerPatientSender sender;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        partner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        partner.createContext("/partner/HISGateways/auth/oauth", exchange -> {
            logins.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            validToken = "tok-" + logins.size();
            byte[] answer = ("{\"access_token\":\"" + validToken + "\",\"expires_in\":3600}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");   // as the real login answers
            exchange.sendResponseHeaders(200, answer.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        partner.createContext("/partner/HISGateways/patient/register", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            authHeaders.add(String.valueOf(auth));
            if (validToken == null || !validToken.equals(auth)) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] answer = answerBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answerStatus, answer.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(answer);
            }
        });
        partner.start();

        properties = new PartnerProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + partner.getAddress().getPort() + "/partner/");
        properties.setAuthFacilityId("4012");
        properties.setAuthUsername("ask");
        properties.setAuthPassword("secret");
        properties.setCoalesceMs(0);   // send each save at once; coalescing has its own test

        ObjectProvider<TaskExecutor> executor = mock(ObjectProvider.class);
        when(executor.getIfAvailable(any())).thenReturn(Runnable::run);   // send on the calling thread in tests

        ApLovValue saudi = new ApLovValue();
        saudi.setKey("lov-sa");
        saudi.setValueCode("SAU");
        saudi.setLovDisplayVale("Saudi Arabia");
        when(lovValues.findByKeyIn(any())).thenReturn(List.of(saudi));

        when(links.findByPatientId(any())).thenAnswer(i -> Optional.ofNullable(savedLinks.get(i.<Long>getArgument(0))));
        when(links.save(any())).thenAnswer(i -> {
            PatientPartnerLink link = i.getArgument(0);
            savedLinks.put(link.getPatientId(), link);
            return link;
        });

        when(countries.getCountryOrThrow(1L)).thenReturn(new CountryDTO(1L, CountryName.SAUDI_ARABIA, "SAU", true));

        // outbox kept in a map, like the table
        org.mockito.Mockito.doAnswer(i -> {
            Long id = i.getArgument(0);
            PatientPartnerOutbox row = outboxRows.computeIfAbsent(id, k -> PatientPartnerOutbox.builder().patientId(k).build());
            if (i.getArgument(1) != null) {
                row.setFacilityId(i.getArgument(1));
                row.setFacilityName(i.getArgument(2));
            }
            return null;
        }).when(outbox).addOrTouch(any(), any(), any());
        org.mockito.Mockito.doAnswer(i -> outboxRows.remove(i.<Long>getArgument(0))).when(outbox).deleteByPatientId(any());
        when(outbox.findByPatientId(any())).thenAnswer(i -> Optional.ofNullable(outboxRows.get(i.<Long>getArgument(0))));
        when(outbox.findAllPatientIds()).thenAnswer(i -> List.copyOf(outboxRows.keySet()));
        when(outbox.save(any())).thenAnswer(i -> {
            PatientPartnerOutbox row = i.getArgument(0);
            outboxRows.put(row.getPatientId(), row);
            return row;
        });

        sender = new PartnerPatientSender(properties, new PartnerPatientMessageBuilder(lovValues, countries),
                patients, documents, links, outbox, addresses, kin, facilities, insurances, json, executor,
                RestClient.builder());
    }

    @AfterEach
    void tearDown() {
        partner.stop(0);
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
        when(documents.findByPatient_IdOrderByIsPrimaryDescIdAsc(50001L)).thenReturn(List.of(
                PatientDocument.builder().patient(p).type(DocumentType.NATIONAL_ID).number("1000000001").countryId(1L)
                        .isPrimary(true).build()));

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        assertThat(bodies).hasSize(1);
        assertThat(authHeaders).containsExactly("tok-1");
        JsonNode login = json.readTree(logins.get(0));
        assertThat(login.path("facilityID").asText()).isEqualTo("4012");
        assertThat(login.path("userName").asText()).isEqualTo("ask");
        assertThat(login.path("password").asText()).isEqualTo("secret");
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
        assertThat(pt.path("nationality").path("code").asText()).isEqualTo("lov-sa");   // the LOV key
        assertThat(pt.path("nationality").path("display").asText()).isEqualTo("Saudi Arabia");
    }

    @Test
    void keepsThePartnerIdAndSendsItBackWithEdits() throws Exception {
        patient(false);

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));
        JsonNode registered = json.readTree(bodies.get(0));
        assertThat(registered.path("patient").path("targetPatientId").isNull()).isTrue();
        PatientPartnerLink link = savedLinks.get(50001L);
        assertThat(link.getPartnerPatientId()).isEqualTo("1000002648");
        assertThat(link.getRegistrationNumber()).isEqualTo("202404127");
        assertThat(link.getLastMessageId()).isEqualTo(registered.path("messageId").asText());
        assertThat(link.getLastPayload()).isEqualTo(bodies.get(0));
        assertThat(link.getLastResponse()).contains("1000002648");

        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));

        assertThat(bodies).hasSize(2);
        JsonNode m = json.readTree(bodies.get(1));
        assertThat(m.path("messageType").asText()).isEqualTo("PATIENT_UPDATED");
        assertThat(m.path("patient").path("id").asLong()).isEqualTo(50001L);
        assertThat(m.path("patient").path("targetPatientId").asText()).isEqualTo("1000002648");
    }

    @Test
    void anEditOfAPatientThePartnerNeverAcceptedIsSentAsARegistration() throws Exception {
        patient(false);

        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));

        JsonNode m = json.readTree(bodies.get(0));
        assertThat(m.path("messageType").asText()).isEqualTo("PATIENT_REGISTERED");
        assertThat(m.path("patient").path("targetPatientId").isNull()).isTrue();
        assertThat(savedLinks).containsKey(50001L);
    }

    @Test
    void anUnsuccessfulAnswerNeverReachesTheSave() {
        patient(false);
        answerBody = "{\"success\":false,\"resultCode\":3,\"message\":\"Duplicate patient\"}";

        assertThatCode(() -> sender.onPatientRegistered(new PatientRegisteredEvent(50001L))).doesNotThrowAnyException();
        assertThat(bodies).hasSize(1);
        assertThat(savedLinks).isEmpty();
    }

    @Test
    void sendsTheInsurancePoliciesPrimaryFirst() throws Exception {
        Patient p = patient(false);
        when(insurances.findByPatient_IdIn(List.of(50001L))).thenReturn(List.of(
                PatientInsurance.builder().id(2L).patient(p).payorId(30L).payerName("Second Payer").isPrimary(false)
                        .build(),
                PatientInsurance.builder().id(1L).patient(p).payorId(10L).payerName("Bupa Arabia").planId(5L)
                        .planCode("GOLD").policyNumber("POL-77").memberCardId("MC-1").relationWithSubscriber("self")
                        .expirationDate(java.time.LocalDate.parse("2027-06-30"))
                        .patientShare(new java.math.BigDecimal("20")).isPrimary(true).build()));

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        JsonNode m = json.readTree(bodies.get(0));
        assertThat(m.path("extensions").toString()).contains("insurance");
        JsonNode first = m.path("insurance").get(0);
        assertThat(m.path("insurance")).hasSize(2);
        assertThat(first.path("isPrimary").asBoolean()).isTrue();
        assertThat(first.path("payer").path("name").asText()).isEqualTo("Bupa Arabia");
        assertThat(first.path("plan").path("code").asText()).isEqualTo("GOLD");
        assertThat(first.path("policyNumber").asText()).isEqualTo("POL-77");
        assertThat(first.path("policyHolder").path("relationWithSubscriber").asText()).isEqualTo("self");
        assertThat(first.path("expirationDate").asText()).isEqualTo("2027-06-30");
        assertThat(first.path("limits").path("patientShare").asInt()).isEqualTo(20);
        assertThat(m.path("insurance").get(1).path("payer").path("name").asText()).isEqualTo("Second Payer");
    }

    @Test
    void sendsTheOtherDetails() throws Exception {
        Patient p = patient(false);
        p.setBloodGroup(BloodGroup.O_POSITIVE);
        p.setMaritalStatus("lov-sa");   // any known key: shows the {code, display} lookup
        p.setEmergencyContactName("Fahad Saleh Al-Qahtani");
        p.setEmergencyContactPhone("0555987654");
        when(documents.findByPatient_IdOrderByIsPrimaryDescIdAsc(50001L)).thenReturn(List.of(
                PatientDocument.builder().patient(p).type(DocumentType.NATIONAL_ID).number("1000000001").countryId(1L)
                        .isPrimary(true).build(),
                PatientDocument.builder().patient(p).type(DocumentType.PASSPORT).number("X0000001").countryId(1L)
                        .isPrimary(false).build()));
        Address address = new Address();
        address.setLocationJson(new AddressLocation(new AddressLocation.Country(1L, "Saudi Arabia", "SAU"),
                new AddressLocation.District(7L, "Riyadh Region", "RIYADH"),
                new AddressLocation.Community(70L, "Riyadh"), new AddressLocation.Area(701L, "Al Malqa")));
        address.setStreetName("Anas Ibn Malik Road");
        address.setPostalZipCode("13521");
        when(addresses.findFirstByPatientIdAndIsCurrentTrueOrderByIdDesc(50001L)).thenReturn(Optional.of(address));
        NextOfKin wife = new NextOfKin();
        wife.setName("Noura Abdullah Al-Qahtani");
        wife.setRelationship(RelationType.SPOUSE);
        wife.setMobileNumber("0555246810");
        when(kin.findByPatientId(50001L)).thenReturn(List.of(wife));

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        JsonNode m = json.readTree(bodies.get(0));
        assertThat(m.path("extensions").get(0).asText()).isEqualTo("otherDetails");
        assertThat(m.path("patient").path("primaryDocument").path("issuingCountry").path("code").asText()).isEqualTo("SAU");
        JsonNode d = m.path("otherDetails");
        assertThat(d.path("bloodGroup").asText()).isEqualTo("O_POSITIVE");
        assertThat(d.path("maritalStatus").path("code").asText()).isEqualTo("lov-sa");
        assertThat(d.path("maritalStatus").path("display").asText()).isEqualTo("Saudi Arabia");
        assertThat(d.path("address").path("district").path("code").asText()).isEqualTo("RIYADH");
        assertThat(d.path("address").path("area").path("code").asText()).isEqualTo("701");
        assertThat(d.path("address").path("area").path("display").asText()).isEqualTo("Al Malqa");
        assertThat(d.path("address").path("streetName").asText()).isEqualTo("Anas Ibn Malik Road");
        assertThat(d.path("emergencyContact").path("phone").asText()).isEqualTo("+966555987654");
        assertThat(d.path("nextOfKin").get(0).path("relationship").asText()).isEqualTo("SPOUSE");
        assertThat(d.path("nextOfKin").get(0).path("mobileNumber").asText()).isEqualTo("+966555246810");
        assertThat(d.path("documents")).hasSize(2);
        assertThat(d.path("documents").get(1).path("type").asText()).isEqualTo("PASSPORT");
        assertThat(d.path("documents").get(1).path("isPrimary").asBoolean()).isFalse();
        assertThat(d.path("documents").get(1).path("issuingCountry").path("display").asText()).isEqualTo("Saudi Arabia");
    }

    @Test
    void savesCloseTogetherAreSentAsOneMessageWithTheLatestData() throws Exception {
        properties.setCoalesceMs(300);
        Patient p = patient(false);

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));   // patient saved
        p.setEmail("new@demo.example");
        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));         // e.g. address saved right after

        long until = System.currentTimeMillis() + 5000;
        while (bodies.isEmpty() && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        Thread.sleep(600);   // nothing else may follow
        assertThat(bodies).hasSize(1);
        JsonNode m = json.readTree(bodies.get(0));
        assertThat(m.path("messageType").asText()).isEqualTo("PATIENT_REGISTERED");
        assertThat(m.path("patient").path("contact").path("email").asText()).isEqualTo("new@demo.example");

        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));         // a later edit
        until = System.currentTimeMillis() + 5000;
        while (bodies.size() < 2 && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        JsonNode edit = json.readTree(bodies.get(1));
        assertThat(edit.path("messageType").asText()).isEqualTo("PATIENT_UPDATED");
        assertThat(edit.path("patient").path("targetPatientId").asText()).isEqualTo("1000002648");
    }

    @Test
    void theSaveRemembersThePatientUntilThePartnerAcceptsIt() {
        patient(false);

        sender.rememberRegistered(new PatientRegisteredEvent(50001L));   // in the save's transaction
        assertThat(outboxRows).containsKey(50001L);

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));  // after commit
        assertThat(bodies).hasSize(1);
        assertThat(outboxRows).isEmpty();
    }

    @Test
    void aFailedSendStaysInTheOutboxWithItsError() {
        patient(false);
        answerStatus = 500;

        sender.rememberUpdated(new PatientUpdatedEvent(50001L));
        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));

        PatientPartnerOutbox row = outboxRows.get(50001L);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getLastError()).contains("HTTP 500");
        assertThat(row.getLastAttemptAt()).isNotNull();
        assertThat(row.getLastPayload()).isEqualTo(bodies.get(bodies.size() - 1));
        assertThat(row.getLastResponse()).startsWith("HTTP 500");
    }

    @Test
    void patientsLeftInTheOutboxAreSentAtStartup() throws Exception {
        patient(false);
        outboxRows.put(50001L, PatientPartnerOutbox.builder().patientId(50001L).build());   // from before a restart

        sender.resendWaitingPatients();

        assertThat(bodies).hasSize(1);
        assertThat(json.readTree(bodies.get(0)).path("patient").path("id").asLong()).isEqualTo(50001L);
        assertThat(outboxRows).isEmpty();
    }

    @Test
    void sendsTheFacilityOfTheSave() throws Exception {
        patient(false);
        // Ask's facility (7), not the partner facility Ask logs in with (4012)
        outboxRows.put(50001L, PatientPartnerOutbox.builder().patientId(50001L)
                .facilityId(7L).facilityName("Clinics - Main Branch").build());

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        JsonNode source = json.readTree(bodies.get(0)).path("source");
        assertThat(source.path("system").asText()).isEqualTo("ASK");
        assertThat(source.path("facilityId").asLong()).isEqualTo(7L);
        assertThat(source.path("facilityName").asText()).isEqualTo("Clinics - Main Branch");
    }

    @Test
    void aSaveWithoutAFacilitySendsTheDefaultFacilityAndAPrivateFlag() throws Exception {
        patient(false);
        // registration from the mobile app: no logged-in facility, private flag never set
        outboxRows.put(50001L, PatientPartnerOutbox.builder().patientId(50001L).build());

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        JsonNode message = json.readTree(bodies.get(0));
        assertThat(message.path("source").path("facilityId").asLong()).isEqualTo(1L);
        assertThat(message.path("patient").path("flags").path("isPrivatePatient").isBoolean()).isTrue();
    }

    @Test
    void logsInOnceAndKeepsTheToken() {
        patient(false);

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));
        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));

        assertThat(bodies).hasSize(2);
        assertThat(logins).hasSize(1);
        assertThat(authHeaders).containsExactly("tok-1", "tok-1");
    }

    @Test
    void logsInAgainWhenThePartnerNoLongerAcceptsTheToken() {
        patient(false);
        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        validToken = "something-else";   // the partner dropped tok-1
        sender.onPatientUpdated(new PatientUpdatedEvent(50001L));

        assertThat(logins).hasSize(2);
        assertThat(bodies).hasSize(2);
        assertThat(authHeaders).containsExactly("tok-1", "tok-1", "tok-2");
        assertThat(outboxRows).isEmpty();
    }

    @Test
    void readsTheTokenFromCommonAnswerShapes() {
        assertThat(sender.extractToken("{\"access_token\":\"a\"}")).isEqualTo("a");
        assertThat(sender.extractToken("{\"token\":\"b\"}")).isEqualTo("b");
        assertThat(sender.extractToken("{\"data\":{\"accessToken\":\"c\"}}")).isEqualTo("c");
        assertThat(sender.extractToken("\"d\"")).isEqualTo("d");
        assertThat(sender.extractToken("eyJhbGciOi.plain")).isEqualTo("eyJhbGciOi.plain");
        assertThat(sender.extractToken("{\"success\":false}")).isNull();
        // the partner's login answers a session object: any field named like *token* is found
        assertThat(sender.extractToken("{\"LoggedFacilityID\":\"4012\",\"LoggedUserDetails\":{\"UserToken\":\"e\"}}"))
                .isEqualTo("e");
        // the partner's real login answer: the token is SessionKey (set as token-field in application.yml)
        properties.setTokenField("SessionKey");
        assertThat(sender.extractToken("{\"LoggedFacilityID\":\"4012\",\"Identity\":{\"UserName\":\"admin\"},"
                + "\"SessionKey\":\"a1-b2\",\"EncryptionDecryptionKey\":\"0.7\"}")).isEqualTo("a1-b2");
        properties.setTokenField("Session.Key");
        assertThat(sender.extractToken("{\"Session\":{\"Key\":\"f\"},\"token\":\"not-this\"}")).isEqualTo("f");
    }

    @Test
    void nothingIsRememberedWhenSwitchedOff() {
        properties.setEnabled(false);
        sender.rememberRegistered(new PatientRegisteredEvent(50001L));
        assertThat(outboxRows).isEmpty();
    }

    @Test
    void blankTextIsSentAsNull() throws Exception {
        Patient p = patient(false);
        p.setEmail("");                 // the partner rejects "" as an invalid e-mail
        p.setSecondName(" ");

        sender.onPatientRegistered(new PatientRegisteredEvent(50001L));

        JsonNode pt = json.readTree(bodies.get(0)).path("patient");
        assertThat(pt.path("contact").path("email").isNull()).isTrue();
        assertThat(pt.path("name").path("second").isNull()).isTrue();
    }

    @Test
    void sendsWithoutDocumentWhenNoneIsSavedYet() throws Exception {
        patient(false);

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
    void partnerErrorsNeverReachTheRegistration() {
        patient(false);

        answerStatus = 500;
        assertThatCode(() -> sender.onPatientRegistered(new PatientRegisteredEvent(50001L))).doesNotThrowAnyException();

        partner.stop(0);   // partner down
        assertThatCode(() -> sender.onPatientRegistered(new PatientRegisteredEvent(50001L))).doesNotThrowAnyException();
    }

    @Test
    void localMobileNumbersBecomeInternational() {
        assertThat(PartnerPatientMessageBuilder.international("0555123456")).isEqualTo("+966555123456");
        assertThat(PartnerPatientMessageBuilder.international("+966555123456")).isEqualTo("+966555123456");
        assertThat(PartnerPatientMessageBuilder.international(" ")).isNull();
    }
}
