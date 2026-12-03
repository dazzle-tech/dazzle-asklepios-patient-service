package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.client.setup.FacilityClient;
import com.dazzle.asklepios.client.setup.dto.FacilityDTO;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.domain.PatientPartnerOutbox;
import com.dazzle.asklepios.repository.AddressRepository;
import com.dazzle.asklepios.repository.NextOfKinRepository;
import com.dazzle.asklepios.repository.PatientDocumentRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.dazzle.asklepios.repository.PatientPartnerOutboxRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.security.SecurityUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Sends a patient to the partner hospital system after a registration or an edit: the patient itself, the
 * current address, relatives or documents. All go to the same endpoint ({@code register-path}).
 *
 * <ol>
 *   <li>In the transaction of the save, the patient is added to patient_partner_outbox, so the send survives
 *       a restart (the row commits or rolls back with the data).</li>
 *   <li>After commit a timer of {@code coalesce-ms} starts; more saves of the same patient meanwhile join it,
 *       so a registration screen (patient, then address, relatives, documents) becomes one message.</li>
 *   <li>When it fires, the message is built from the data as it is then and posted. Accepted: the outbox row
 *       is removed and the partner's id kept in patient_partner_link. Not accepted or not reachable: the
 *       error is kept on the row and the send is tried again later ({@link #RETRY_DELAYS_MS}).</li>
 *   <li>At startup the outbox is read once and every patient still in it is sent again.</li>
 * </ol>
 *
 * Nothing here can delay or fail the save itself. Edits carry the partner's id as
 * {@code patient.targetPatientId}; a patient the partner never accepted is sent as PATIENT_REGISTERED.
 */
@Component
public class PartnerPatientSender {

    private static final Logger LOG = LoggerFactory.getLogger(PartnerPatientSender.class);

    /** Wait before each new try after a failed send: 1, 5, 15, 30 minutes, then hourly. */
    static final long[] RETRY_DELAYS_MS = {60_000, 300_000, 900_000, 1_800_000, 3_600_000};
    /** After this many failed tries the row stays in the outbox (with its last error) and is not tried again. */
    static final int MAX_ATTEMPTS = 10;

    private final PartnerProperties properties;
    private final PartnerPatientMessageBuilder builder;
    private final PatientRepository patientRepository;
    private final PatientDocumentRepository documentRepository;
    private final PatientPartnerLinkRepository linkRepository;
    private final PatientPartnerOutboxRepository outboxRepository;
    private final AddressRepository addressRepository;
    private final NextOfKinRepository nextOfKinRepository;
    private final ObjectMapper objectMapper;
    private final TaskExecutor executor;
    private final RestClient.Builder restClientBuilder;
    private volatile RestClient restClient;
    private volatile ScheduledExecutorService scheduler;
    /** Patients with a send already planned (timer running), so a new save does not plan a second one. */
    private final Set<Long> planned = ConcurrentHashMap.newKeySet();
    /** One lock per patient, so that patient's sends run one after another. */
    private final Map<Long, Object> locks = new ConcurrentHashMap<>();
    /** Facility names already read from setup-service. */
    private final Map<Long, String> facilityNames = new ConcurrentHashMap<>();
    private final FacilityClient facilityClient;
    private final PatientInsuranceRepository insuranceRepository;

    public PartnerPatientSender(PartnerProperties properties, PartnerPatientMessageBuilder builder,
                                PatientRepository patientRepository, PatientDocumentRepository documentRepository,
                                PatientPartnerLinkRepository linkRepository,
                                PatientPartnerOutboxRepository outboxRepository,
                                AddressRepository addressRepository, NextOfKinRepository nextOfKinRepository,
                                FacilityClient facilityClient, PatientInsuranceRepository insuranceRepository,
                                ObjectMapper objectMapper,
                                // Spring Boot's pool; taskScheduler is a TaskExecutor too, so name the one wanted
                                @Qualifier("applicationTaskExecutor") ObjectProvider<TaskExecutor> executor,
                                RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.builder = builder;
        this.patientRepository = patientRepository;
        this.documentRepository = documentRepository;
        this.linkRepository = linkRepository;
        this.outboxRepository = outboxRepository;
        this.addressRepository = addressRepository;
        this.nextOfKinRepository = nextOfKinRepository;
        this.facilityClient = facilityClient;
        this.insuranceRepository = insuranceRepository;
        this.objectMapper = objectMapper;
        this.executor = executor.getIfAvailable(() -> new SimpleAsyncTaskExecutor("partner-sender-"));
        this.restClientBuilder = restClientBuilder;
    }

    // ---- 1. in the save's transaction --------------------------------------------------------------

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void rememberRegistered(PatientRegisteredEvent event) {
        remember(event.patientId());
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void rememberUpdated(PatientUpdatedEvent event) {
        remember(event.patientId());
    }

    /** Runs in the user's request, so the facility comes from the user's token. */
    private void remember(Long patientId) {
        if (properties.isActive() && patientId != null) {
            Long facilityId = SecurityUtils.getCurrentUserFacility().orElse(null);
            outboxRepository.addOrTouch(patientId, facilityId, facilityName(facilityId));
        }
    }

    /** The facility's name from setup-service (needs the user's token); null if it cannot be read. */
    private String facilityName(Long facilityId) {
        if (facilityId == null) {
            return null;
        }
        String known = facilityNames.get(facilityId);
        if (known != null) {
            return known;
        }
        try {
            FacilityDTO facility = facilityClient.getFacility(facilityId);
            if (facility != null && facility.name() != null) {
                facilityNames.put(facilityId, facility.name());
                return facility.name();
            }
        } catch (Exception e) {
            LOG.warn("[PARTNER] could not read the name of facility {}: {}", facilityId, e.getMessage());
        }
        return null;
    }

    // ---- 2. after commit ---------------------------------------------------------------------------

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPatientRegistered(PatientRegisteredEvent event) {
        plan(event.patientId(), properties.getCoalesceMs());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPatientUpdated(PatientUpdatedEvent event) {
        plan(event.patientId(), properties.getCoalesceMs());
    }

    // ---- 4. at startup -----------------------------------------------------------------------------

    @EventListener(ApplicationReadyEvent.class)
    public void resendWaitingPatients() {
        if (!properties.isActive()) {
            return;
        }
        try {
            List<Long> waiting = outboxRepository.findAllPatientIds();
            if (!waiting.isEmpty()) {
                LOG.info("[PARTNER] {} patient(s) waiting in the outbox since before startup; sending them", waiting.size());
            }
            waiting.forEach(id -> plan(id, properties.getCoalesceMs()));
        } catch (Exception e) {
            LOG.warn("[PARTNER] could not read the outbox at startup: {}", e.getMessage());
        }
    }

    /** Starts the patient's timer unless one is already running. */
    private void plan(Long patientId, long delayMs) {
        if (!properties.isActive() || patientId == null || !planned.add(patientId)) {
            return;
        }
        try {
            if (delayMs <= 0) {
                executor.execute(() -> flush(patientId));
            } else {
                scheduler().schedule(() -> executor.execute(() -> flush(patientId)), delayMs, TimeUnit.MILLISECONDS);
            }
        } catch (Exception e) {
            planned.remove(patientId);
            LOG.warn("[PARTNER] could not plan the send for patientId={}: {}", patientId, e.getMessage());
        }
    }

    // ---- 3. the send -------------------------------------------------------------------------------

    /** Builds the message from the patient's current data and sends it. Never throws. */
    @SuppressWarnings("unchecked")
    void flush(Long patientId) {
        synchronized (locks.computeIfAbsent(patientId, k -> new Object())) {
            planned.remove(patientId);   // a save from now on plans a new send, which waits for this one
            try {
                Patient patient = patientRepository.findById(patientId).orElse(null);
                if (patient == null || Boolean.TRUE.equals(patient.getIsUnknown())) {
                    outboxRepository.deleteByPatientId(patientId);
                    return;
                }
                String targetPatientId = linkRepository.findByPatientId(patientId)
                        .map(PatientPartnerLink::getPartnerPatientId).orElse(null);
                String type = targetPatientId == null
                        ? PartnerPatientMessageBuilder.PATIENT_REGISTERED
                        : PartnerPatientMessageBuilder.PATIENT_UPDATED;
                List<PatientDocument> documents = documentRepository.findByPatient_IdOrderByIsPrimaryDescIdAsc(patientId);
                PatientDocument primary = documents.stream()
                        .filter(d -> Boolean.TRUE.equals(d.getIsPrimary())).findFirst().orElse(null);
                PartnerPatientData data = new PartnerPatientData(patient, primary, documents,
                        addressRepository.findFirstByPatientIdAndIsCurrentTrueOrderByIdDesc(patientId).orElse(null),
                        nextOfKinRepository.findByPatientId(patientId),
                        insuranceRepository.findByPatient_IdIn(List.of(patientId)).stream()
                                .sorted(Comparator.comparing((PatientInsurance i) -> !Boolean.TRUE.equals(i.getIsPrimary()))
                                        .thenComparing(PatientInsurance::getId)).toList());
                PatientPartnerOutbox row = outboxRepository.findByPatientId(patientId).orElse(null);
                // Ask's own facility (the one the user saved in); the partner maps it on its side.
                // Saves without a logged-in facility (the mobile app) use the configured default.
                Long facilityId = row == null ? null : row.getFacilityId();
                String facilityName = row == null ? null : row.getFacilityName();
                if (facilityId == null) {
                    facilityId = properties.getDefaultFacilityId();
                    facilityName = null;
                }
                Map<String, Object> message = builder.build(data, type, targetPatientId, facilityId, facilityName);

                String body = objectMapper.writeValueAsString(message);
                SendResult result = send(patientId, type, String.valueOf(message.get("messageId")), body);
                if (result.error() == null) {
                    outboxRepository.deleteByPatientId(patientId);
                } else {
                    failed(patientId, result.error(), body, result.response());
                }
            } catch (Exception e) {
                LOG.warn("[PARTNER] could not send the message for patientId={}: {}", patientId, e.getMessage());
                failed(patientId, "not sent: " + e.getMessage(), null, null);
            }
        }
    }

    /** Keeps the error on the outbox row and plans the next try, unless the tries are used up. */
    private void failed(Long patientId, String error, String payload, String response) {
        try {
            PatientPartnerOutbox row = outboxRepository.findByPatientId(patientId)
                    .orElseGet(() -> PatientPartnerOutbox.builder().patientId(patientId).build());
            row.setAttempts(row.getAttempts() + 1);
            row.setLastError(error.length() > 500 ? error.substring(0, 500) : error);
            row.setLastAttemptAt(Instant.now());
            if (payload != null) {
                row.setLastPayload(payload);
            }
            row.setLastResponse(response);
            outboxRepository.save(row);
            if (row.getAttempts() >= MAX_ATTEMPTS) {
                LOG.warn("[PARTNER] patientId={} not sent after {} tries; left in patient_partner_outbox",
                        patientId, row.getAttempts());
                return;
            }
            plan(patientId, RETRY_DELAYS_MS[Math.min(row.getAttempts() - 1, RETRY_DELAYS_MS.length - 1)]);
        } catch (Exception e) {
            LOG.warn("[PARTNER] patientId={} could not record the failed send: {}", patientId, e.getMessage());
        }
    }

    /** The outcome of one send: error is null when the partner accepted; response is its full answer, if any. */
    record SendResult(String error, String response) {}

    /** Posts one message and logs the outcome. Never throws. */
    SendResult send(Long patientId, String messageType, String messageId, String body) {
        if (properties.isLogPayload()) {
            // local testing only: the message holds the patient's personal data
            LOG.info("[PARTNER] {} patientId={} sending:\n{}", messageType, patientId, body);
        }
        try {
            ResponseEntity<String> response;
            try {
                response = post(properties.getRegisterPath(), body, token(false));
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() != 401 || !properties.isLoginConfigured()) {
                    throw e;
                }
                response = post(properties.getRegisterPath(), body, token(true));   // token expired early: log in again once
            }
            JsonNode answer = parse(response.getBody());
            if (answer != null && answer.path("success").asBoolean(false)) {
                LOG.info("[PARTNER] {} patientId={} accepted: partnerPatientId={} registrationNumber={} message={}",
                        messageType, patientId, text(answer, "patientId"), text(answer, "registrationNumber"),
                        text(answer, "message"));
                saveLink(patientId, text(answer, "patientId"), text(answer, "registrationNumber"), messageId,
                        body, response.getBody());
                return new SendResult(null, response.getBody());
            }
            String reason = "not accepted: HTTP " + response.getStatusCode().value()
                    + " resultCode=" + text(answer, "resultCode")
                    + " message=" + (answer == null ? shorten(response.getBody()) : text(answer, "message"));
            LOG.warn("[PARTNER] {} patientId={} {}", messageType, patientId, reason);
            return new SendResult(reason, "HTTP " + response.getStatusCode().value() + " " + response.getBody());
        } catch (LoginFailedException e) {
            String reason = "login failed: " + e.getMessage();
            LOG.warn("[PARTNER] {} patientId={} {}", messageType, patientId, reason);
            return new SendResult(reason, reason);
        } catch (RestClientResponseException e) {
            String reason = "rejected: HTTP " + e.getStatusCode().value() + " " + shorten(e.getResponseBodyAsString());
            LOG.warn("[PARTNER] {} patientId={} {}", messageType, patientId, reason);
            return new SendResult(reason, "HTTP " + e.getStatusCode().value() + " " + e.getResponseBodyAsString());
        } catch (Exception e) {
            String reason = "partner not reachable: "
                    + com.dazzle.asklepios.integration.encounterexport.VisitExportService.describe(e);
            LOG.warn("[PARTNER] {} patientId={} {}", messageType, patientId, reason);
            return new SendResult(reason, reason);
        }
    }

    /**
     * Posts a JSON body to another path of the partner, with the same login (logs in again once on 401).
     * Used by the visit channel. Throws on HTTP errors and when the login fails.
     */
    public ResponseEntity<String> postJson(String path, String body) {
        try {
            return post(visitClient(), path, body, token(false));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 401 || !properties.isLoginConfigured()) {
                throw e;
            }
            return post(visitClient(), path, body, token(true));
        }
    }

    private ResponseEntity<String> post(String path, String body, String token) {
        return post(client(), path, body, token);
    }

    private ResponseEntity<String> post(RestClient client, String path, String body, String token) {
        RestClient.RequestBodySpec request = client.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            request = request.header(properties.getTokenHeader(), properties.getTokenPrefix() + token);
        }
        // read as bytes: the partner may answer with any content type (e.g. application/octet-stream)
        ResponseEntity<byte[]> raw = request.body(body).retrieve().toEntity(byte[].class);
        return ResponseEntity.status(raw.getStatusCode()).headers(raw.getHeaders()).body(utf8(raw.getBody()));
    }

    // ---- login token -------------------------------------------------------------------------------

    private String token;
    private Instant tokenValidUntil = Instant.EPOCH;

    /**
     * The token from the partner's login ({@code auth-path}), kept until shortly before it expires.
     * Null when no login is configured (messages then go without a token).
     */
    synchronized String token(boolean renew) {
        if (!properties.isLoginConfigured()) {
            return null;
        }
        if (!renew && token != null && Instant.now().isBefore(tokenValidUntil)) {
            return token;
        }
        token = null;
        String answer;
        try {
            Map<String, Object> login = new java.util.LinkedHashMap<>();
            login.put("facilityID", properties.getAuthFacilityId());
            login.put("userName", properties.getAuthUsername());
            login.put("password", properties.getAuthPassword());
            byte[] answerBytes = client().post()
                    .uri(properties.getAuthPath())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(login))
                    .retrieve()
                    .body(byte[].class);   // any content type; the login answers application/octet-stream
            answer = utf8(answerBytes);
        } catch (RestClientResponseException e) {
            throw new LoginFailedException("HTTP " + e.getStatusCode().value() + " " + shorten(e.getResponseBodyAsString()));
        } catch (Exception e) {
            throw new LoginFailedException(e.getMessage());
        }
        String found = extractToken(answer);
        if (found == null) {
            // field names only: the answer holds session data that should not go to the log
            throw new LoginFailedException("no token in the answer; its fields are " + fieldNames(answer)
                    + " (set PARTNER_TOKEN_FIELD to the one that holds the token)");
        }
        JsonNode node = parse(answer);
        long seconds = node != null && node.path("expires_in").canConvertToLong() && node.path("expires_in").asLong() > 0
                ? node.path("expires_in").asLong()
                : properties.getTokenTtlSeconds();
        tokenValidUntil = Instant.now().plusSeconds(Math.max(30, seconds - 60));   // renew a minute early
        token = found;
        LOG.info("[PARTNER] logged in to the partner; token kept for about {} s", seconds);
        return token;
    }

    /**
     * Token from the login answer: the configured {@code token-field} (a dotted path) if set; else a common field
     * name (also under data/result); else any field whose name contains "token"; else the whole body as text.
     */
    String extractToken(String answer) {
        if (answer == null || answer.isBlank()) {
            return null;
        }
        JsonNode node = parse(answer);
        if (node == null) {
            return answer.trim();   // plain-text token
        }
        if (node.isTextual()) {
            return node.asText();
        }
        String configured = properties.getTokenField();
        if (configured != null && !configured.isBlank()) {
            JsonNode at = node;
            for (String part : configured.trim().split("\\.")) {
                at = at == null ? null : at.get(part);
            }
            return at == null || at.isNull() || at.isContainerNode() || at.asText().isBlank() ? null : at.asText();
        }
        String[] names = {"access_token", "accessToken", "token", "Token", "jwt", "id_token"};
        for (JsonNode candidate : new JsonNode[]{node, node.get("data"), node.get("Data"), node.get("result"), node.get("Result")}) {
            if (candidate == null || !candidate.isObject()) {
                continue;
            }
            for (String name : names) {
                String value = text(candidate, name);
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return anyTokenField(node);
    }

    /** First text field, at any depth, whose name contains "token" (any case). */
    private static String anyTokenField(JsonNode node) {
        if (node == null || !node.isContainerNode()) {
            return null;
        }
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                JsonNode v = e.getValue();
                if (e.getKey().toLowerCase(java.util.Locale.ROOT).contains("token") && v.isValueNode()
                        && !v.isNull() && !v.asText().isBlank()) {
                    return v.asText();
                }
            }
        }
        for (JsonNode child : node) {
            String found = anyTokenField(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** The answer's field names (dotted for nested ones), without values. */
    private String fieldNames(String answer) {
        JsonNode node = parse(answer);
        if (node == null || !node.isObject()) {
            return "(not a JSON object)";
        }
        List<String> names = new java.util.ArrayList<>();
        collectNames(node, "", names);
        return names.toString();
    }

    private static void collectNames(JsonNode node, String prefix, List<String> names) {
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            String name = prefix + e.getKey();
            if (e.getValue().isObject() && names.size() < 80) {
                collectNames(e.getValue(), name + ".", names);
            } else if (names.size() < 80) {
                names.add(name);
            }
        }
    }

    private static String utf8(byte[] bytes) {
        return bytes == null ? null : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    static class LoginFailedException extends RuntimeException {
        LoginFailedException(String message) {
            super(message);
        }
    }

    /** Keeps the partner's id for this patient; an answer without one changes nothing. Never throws. */
    private void saveLink(Long patientId, String partnerPatientId, String registrationNumber, String messageId,
                          String payload, String response) {
        if (partnerPatientId == null || partnerPatientId.isBlank()) {
            LOG.warn("[PARTNER] patientId={} accepted without a partner patientId; nothing to link", patientId);
            return;
        }
        try {
            PatientPartnerLink link = linkRepository.findByPatientId(patientId)
                    .orElseGet(() -> PatientPartnerLink.builder().patientId(patientId).build());
            link.setPartnerPatientId(partnerPatientId);
            if (registrationNumber != null) {
                link.setRegistrationNumber(registrationNumber);
            }
            link.setLastMessageId(messageId);
            link.setLastSentAt(Instant.now());
            link.setLastPayload(payload);
            link.setLastResponse(response);
            linkRepository.save(link);
        } catch (Exception e) {
            LOG.warn("[PARTNER] patientId={} accepted but the link could not be saved: {}", patientId, e.getMessage());
        }
    }

    private ScheduledExecutorService scheduler() {
        ScheduledExecutorService s = scheduler;
        if (s == null) {
            synchronized (this) {
                s = scheduler;
                if (s == null) {
                    s = Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "partner-sender-timer");
                        t.setDaemon(true);
                        return t;
                    });
                    scheduler = s;
                }
            }
        }
        return s;
    }

    /** Timers still running are dropped; their patients stay in the outbox and go out at the next startup. */
    @PreDestroy
    void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    private volatile RestClient visitRestClient;

    /** Same partner, longer read timeout (visit-api-read-timeout-ms). */
    private RestClient visitClient() {
        RestClient c = visitRestClient;
        if (c == null) {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(properties.getConnectTimeoutMs());
            factory.setReadTimeout(properties.getVisitApiReadTimeoutMs());
            c = restClientBuilder.clone()
                    .baseUrl(properties.getBaseUrl().replaceAll("/+$", ""))
                    .requestFactory(factory)
                    .build();
            visitRestClient = c;
        }
        return c;
    }

    private RestClient client() {
        RestClient c = restClient;
        if (c == null) {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(properties.getConnectTimeoutMs());
            factory.setReadTimeout(properties.getReadTimeoutMs());
            c = restClientBuilder.clone()
                    .baseUrl(properties.getBaseUrl().replaceAll("/+$", ""))
                    .requestFactory(factory)
                    .build();
            restClient = c;
        }
        return c;
    }

    private JsonNode parse(String body) {
        try {
            return body == null ? null : objectMapper.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        return node == null || node.get(field) == null || node.get(field).isNull() ? null : node.get(field).asText();
    }

    private static String shorten(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
