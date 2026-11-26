package com.dazzle.asklepios.integration.apex;

import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.repository.PatientDocumentRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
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

/**
 * Sends a newly registered patient to Apex once the registration is committed.
 *
 * The message is built in the request thread right after commit and posted on a background thread,
 * so a slow or unavailable Apex never delays or fails the registration. The outcome (Apex MRN or
 * error) is written to the log.
 */
@Component
public class ApexPatientSender {

    private static final Logger LOG = LoggerFactory.getLogger(ApexPatientSender.class);

    private final ApexProperties properties;
    private final ApexPatientMessageBuilder builder;
    private final PatientRepository patientRepository;
    private final PatientDocumentRepository documentRepository;
    private final ObjectMapper objectMapper;
    private final TaskExecutor executor;
    private final RestClient.Builder restClientBuilder;
    private volatile RestClient restClient;

    public ApexPatientSender(ApexProperties properties, ApexPatientMessageBuilder builder,
                             PatientRepository patientRepository, PatientDocumentRepository documentRepository,
                             ObjectMapper objectMapper, ObjectProvider<TaskExecutor> executor,
                             RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.builder = builder;
        this.patientRepository = patientRepository;
        this.documentRepository = documentRepository;
        this.objectMapper = objectMapper;
        this.executor = executor.getIfAvailable(() -> new SimpleAsyncTaskExecutor("apex-sender-"));
        this.restClientBuilder = restClientBuilder;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPatientRegistered(PatientRegisteredEvent event) {
        if (!properties.isActive()) {
            return;
        }
        try {
            Patient patient = patientRepository.findById(event.patientId()).orElse(null);
            if (patient == null || Boolean.TRUE.equals(patient.getIsUnknown())) {
                return;
            }
            PatientDocument primary = documentRepository.findFirstByPatient_IdAndIsPrimaryTrue(patient.getId()).orElse(null);
            String body = objectMapper.writeValueAsString(builder.build(patient, primary));
            executor.execute(() -> send(patient.getId(), body));
        } catch (Exception e) {
            LOG.warn("[APEX] could not prepare the message for patientId={}: {}", event.patientId(), e.getMessage());
        }
    }

    /** Posts one message and logs the outcome. Never throws. */
    void send(Long patientId, String body) {
        try {
            ResponseEntity<String> response = client().post()
                    .uri("/api/patients")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Api-Key", properties.getApiKey() == null ? "" : properties.getApiKey())
                    .body(body)
                    .retrieve()
                    .toEntity(String.class);
            JsonNode answer = parse(response.getBody());
            LOG.info("[APEX] patientId={} sent: HTTP {} status={} apexMrn={}", patientId,
                    response.getStatusCode().value(), text(answer, "status"), text(answer, "apexMrn"));
        } catch (RestClientResponseException e) {
            LOG.warn("[APEX] patientId={} rejected by Apex: HTTP {} {}", patientId,
                    e.getStatusCode().value(), shorten(e.getResponseBodyAsString()));
        } catch (Exception e) {
            LOG.warn("[APEX] patientId={} not sent, Apex not reachable: {}", patientId, e.getMessage());
        }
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
        return node == null || node.get(field) == null ? null : node.get(field).asText();
    }

    private static String shorten(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
