package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.PartnerInboundVisit;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.repository.PartnerInboundVisitRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Visits the partner hospital system sends to Ask. The format of the visit itself is not agreed yet, so it is kept
 * exactly as received; turning it into an Ask visit comes later.
 * <pre>
 *   POST /api/patient/integration/partner/visits      (X-Api-Key: PARTNER_INBOUND_API_KEY)
 *   {
 *     "encounterId": "V-1001",          the visit id in the partner system (required)
 *     "patientId": "1000002663",        the partner's patient id, the Ask id, or "askId_partnerId" (required)
 *     "visit": { ... }                  the visit JSON, any shape (required; "json" is accepted too)
 *   }
 * </pre>
 * The same encounterId sent again replaces the kept JSON (version + 1). The Ask patient is found from the partner id
 * (patient_partner_link), the Ask id, or "askId_partnerId"; an unknown patient is still kept, with no Ask patient.
 */
@Service
public class PartnerInboundVisitService {

    private static final Logger LOG = LoggerFactory.getLogger(PartnerInboundVisitService.class);
    private static final Pattern ASK_AND_PARTNER = Pattern.compile("(\\d+)_(.+)");

    /** Largest message accepted (characters). */
    static final int MAX_BODY_CHARS = 5 * 1024 * 1024;

    private final PartnerInboundVisitRepository visits;
    private final PatientRepository patients;
    private final PatientPartnerLinkRepository links;
    private final ObjectMapper objectMapper;

    public PartnerInboundVisitService(PartnerInboundVisitRepository visits, PatientRepository patients,
                                      PatientPartnerLinkRepository links, ObjectMapper objectMapper) {
        this.visits = visits;
        this.patients = patients;
        this.links = links;
        this.objectMapper = objectMapper;
    }

    /** The answer to send back: HTTP status and body. */
    public record Answer(int status, Map<String, Object> body) {}

    public Answer receive(String body) {
        if (body == null || body.isBlank()) {
            return error(400, null, "Empty body.");
        }
        if (body.length() > MAX_BODY_CHARS) {
            return error(413, null, "Message too large.");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception e) {
            return error(400, null, "Body is not valid JSON.");
        }
        if (root == null || !root.isObject()) {
            return error(400, null, "Body must be a JSON object.");
        }
        String encounterId = firstText(root, "encounterId", "encounter_id");
        String patientId = firstText(root, "patientId", "patient_id");
        JsonNode visit = root.hasNonNull("visit") ? root.get("visit") : root.get("json");
        if (encounterId == null || patientId == null) {
            return error(400, encounterId, "encounterId and patientId are required.");
        }
        if (encounterId.length() > 100 || patientId.length() > 100) {
            return error(400, encounterId, "encounterId and patientId must be at most 100 characters.");
        }
        if (visit == null || visit.isNull() || !(visit.isObject() || visit.isArray())) {
            return error(400, encounterId, "visit (the visit JSON) is required.");
        }

        Long askPatientId = askPatient(patientId);
        String payload = visit.toString();
        PartnerInboundVisit saved;
        try {
            saved = keep(encounterId, patientId, askPatientId, payload);
        } catch (DataIntegrityViolationException e) {
            // the same visit saved by a parallel request: this one replaces it
            saved = keep(encounterId, patientId, askPatientId, payload);
        }
        LOG.info("[PARTNER-IN] visit encounterId={} received (version {}) for patientId={} (sent as {})",
                encounterId, saved.getVersion(), askPatientId, patientId);
        return ok(saved, askPatientId == null ? "Received; patient not found in Ask." : "Received.");
    }

    private PartnerInboundVisit keep(String encounterId, String patientId, Long askPatientId, String payload) {
        PartnerInboundVisit row = visits.findByPartnerEncounterId(encounterId).orElse(null);
        if (row == null) {
            row = PartnerInboundVisit.builder().partnerEncounterId(encounterId).build();
        } else {
            row.setVersion(row.getVersion() + 1);
            row.setStatus(PartnerInboundVisit.RECEIVED);   // changed: to be processed again
            row.setError(null);
        }
        row.setPartnerPatientId(patientId);
        row.setPatientId(askPatientId);
        row.setPayload(payload);
        row.setLastReceivedAt(Instant.now());
        return visits.saveAndFlush(row);
    }

    /** The Ask patient: the partner id in the link first, then "askId_partnerId", then an Ask id. */
    Long askPatient(String patientId) {
        Long linked = links.findFirstByPartnerPatientIdOrderByIdDesc(patientId)
                .map(PatientPartnerLink::getPatientId).orElse(null);
        if (linked != null) {
            return linked;
        }
        Matcher both = ASK_AND_PARTNER.matcher(patientId);
        if (both.matches()) {
            Long ask = Long.valueOf(both.group(1));
            if (patients.existsById(ask)) {
                return ask;
            }
        }
        try {
            long ask = Long.parseLong(patientId);
            return patients.existsById(ask) ? ask : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Answer ok(PartnerInboundVisit visit, String message) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("success", true);
        b.put("resultCode", 0);
        b.put("encounterId", visit.getPartnerEncounterId());
        b.put("patientId", visit.getPatientId());
        b.put("version", visit.getVersion());
        b.put("message", message);
        return new Answer(200, b);
    }

    private static Answer error(int status, String encounterId, String message) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("success", false);
        b.put("resultCode", status);
        b.put("encounterId", encounterId);
        b.put("message", message);
        return new Answer(status, b);
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String f : fields) {
            JsonNode v = node.get(f);
            if (v != null && !v.isNull() && !v.isContainerNode()) {
                String s = v.asText().trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }
}
