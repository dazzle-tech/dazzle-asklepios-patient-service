package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.integration.partner.PartnerPatientSender;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Posts each closed visit to the partner's encounter import, with the same login as the patient messages:
 * {@code POST <PARTNER_BASE_URL><visit-api-path>}, where {patientId} is the Ask patient id and {encounterId} the
 * Ask visit number (the partner registers a patient it does not know yet). Body = the visit JSON.
 * The partner answers {success, message, detailedMessage, result}; success false = not delivered (tried again).
 * Off while {@code PARTNER_VISIT_API_PATH} is empty.
 */
@Component
public class PartnerApiVisitChannel implements VisitDeliveryChannel {

    public static final String NAME = "PARTNER_API";

    private final PartnerProperties properties;
    private final PartnerPatientSender partner;
    private final ObjectMapper objectMapper;

    public PartnerApiVisitChannel(PartnerProperties properties, PartnerPatientSender partner, ObjectMapper objectMapper) {
        this.properties = properties;
        this.partner = partner;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isOn() {
        return properties.isVisitApiOn();
    }

    @Override
    public boolean needsPartnerPatientId() {
        return false;   // the path takes Ask's ids
    }

    @Override
    public Delivered deliver(Map<String, Object> message, Long askPatientId, String partnerPatientId, Long encounterId)
            throws Exception {
        String path = path(askPatientId, visitNumber(message, encounterId));
        String body = objectMapper.writeValueAsString(message);
        ResponseEntity<String> response;
        try {
            response = partner.postJson(path, body);
        } catch (RestClientResponseException e) {
            throw new NotAccepted("HTTP " + e.getStatusCode().value() + " " + answerText(e.getResponseBodyAsString()));
        }
        JsonNode answer = parse(response.getBody());
        if (answer == null || !answer.path("success").asBoolean(false)) {
            throw new NotAccepted("HTTP " + response.getStatusCode().value() + " " + answerText(response.getBody()));
        }
        return new Delivered((properties.isVisitApiValidateOnly() ? "validated only: " : "") + path, response.getBody());
    }

    /** The path with Ask's ids; ?validateOnly=true while testing. */
    String path(Long askPatientId, String visitNumber) {
        String p = properties.getVisitApiPath().trim()
                .replace("{patientId}", UriUtils.encodePathSegment(String.valueOf(askPatientId), StandardCharsets.UTF_8))
                .replace("{encounterId}", UriUtils.encodePathSegment(visitNumber, StandardCharsets.UTF_8));
        if (properties.isVisitApiValidateOnly()) {
            p += (p.contains("?") ? "&" : "?") + "validateOnly=true";
        }
        return p;
    }

    private static String visitNumber(Map<String, Object> message, Long encounterId) {
        if (message.get("encounter") instanceof Map<?, ?> e && e.get("encounterNumber") instanceof String n && !n.isBlank()) {
            return n;
        }
        return String.valueOf(encounterId);
    }

    /** message + detailedMessage of the partner's answer, else the start of the body. */
    private String answerText(String body) {
        JsonNode a = parse(body);
        if (a == null) {
            return body == null ? "" : body.length() > 300 ? body.substring(0, 300) : body;
        }
        String message = a.path("message").asText("");
        String detail = a.path("detailedMessage").asText("");
        return detail.isBlank() ? message : message + " (" + detail + ")";
    }

    private JsonNode parse(String body) {
        try {
            return body == null || body.isBlank() ? null : objectMapper.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    /** The partner did not take the visit; the message says why. */
    static class NotAccepted extends Exception {
        NotAccepted(String message) {
            super(message);
        }
    }
}
