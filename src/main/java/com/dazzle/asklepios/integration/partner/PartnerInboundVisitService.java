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
 * Two ways to send it to {@code POST /api/patient/integration/partner/visits} (X-Api-Key: PARTNER_INBOUND_API_KEY):
 * <pre>
 *   1. the partner's visit file as it is: the ids are read from it
 *      { "encounter": { "ENCOUNTER_ID": "E08732", "PATIENT_ID": "1000002662", ... }, "diagnoses": [...], ... }
 *
 *   2. wrapped:
 *      { "encounterId": "E08732", "patientId": "1000002662", "visit": { ... } }     ("json" instead of "visit" works too)
 * </pre>
 * Either way the ids may also come as query parameters ({@code ?encounterId=&patientId=&askPatientId=}).
 * {@code askPatientId} is Ask's patient id (the first part of the agreed file name); without it the Ask patient is
 * found from the partner id (patient_partner_link), "askId_partnerId", or an Ask id. An unknown patient is still kept.
 * The same encounterId sent again replaces the kept JSON (version + 1).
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
    private final PartnerVisitImporter importer;
    private final PartnerProperties properties;

    public PartnerInboundVisitService(PartnerInboundVisitRepository visits, PatientRepository patients,
                                      PatientPartnerLinkRepository links, ObjectMapper objectMapper,
                                      PartnerVisitImporter importer, PartnerProperties properties) {
        this.visits = visits;
        this.patients = patients;
        this.links = links;
        this.objectMapper = objectMapper;
        this.importer = importer;
        this.properties = properties;
    }

    /** The answer to send back: HTTP status and body. */
    public record Answer(int status, Map<String, Object> body) {}

    public Answer receive(String body) {
        return receive(body, null, null, null);
    }

    /** The body, plus ids given as query parameters (any may be null). */
    public Answer receive(String body, String encounterIdParam, String patientIdParam, String askPatientIdParam) {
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
        JsonNode wrapped = root.hasNonNull("visit") ? root.get("visit") : root.get("json");
        // not wrapped: the body is the visit file itself
        JsonNode visit = wrapped != null ? wrapped : root;
        JsonNode header = visit.isObject() ? visit.path("encounter") : null;
        String encounterId = firstNonNull(clean(encounterIdParam), firstText(root, "encounterId", "encounter_id"),
                firstText(header, "ENCOUNTER_ID", "encounterId", "encounter_id"));
        String patientId = firstNonNull(clean(patientIdParam), firstText(root, "patientId", "patient_id"),
                firstText(header, "PATIENT_ID", "patientId", "patient_id"));
        String askIdGiven = firstNonNull(clean(askPatientIdParam), firstText(root, "askPatientId"));
        if (encounterId == null || patientId == null) {
            return error(400, encounterId, "encounterId and patientId are required "
                    + "(encounter.ENCOUNTER_ID and encounter.PATIENT_ID in the visit, or given beside it).");
        }
        if (encounterId.length() > 100 || patientId.length() > 100) {
            return error(400, encounterId, "encounterId and patientId must be at most 100 characters.");
        }
        if (visit.isNull() || !(visit.isObject() || visit.isArray())
                || (wrapped == null && !root.path("encounter").isObject())) {
            return error(400, encounterId, "The visit JSON is required: the visit file itself (with its \"encounter\") "
                    + "or wrapped in \"visit\".");
        }

        Long askPatientId = askIdGiven != null && askIdGiven.matches("\\d{1,18}")
                && patients.existsById(Long.valueOf(askIdGiven)) ? Long.valueOf(askIdGiven) : askPatient(patientId);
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
        if (askPatientId == null) {
            return ok(saved, "Received; patient not found in Ask.", null);
        }
        if (!properties.isInboundCreateVisits()) {
            return ok(saved, "Received.", null);
        }
        PartnerVisitImporter.Imported imported = makeAskVisit(saved);
        return ok(saved, imported == null ? "Received; not added as an Ask visit: " + saved.getError() : "Received.", imported);
    }

    /** The Ask visit of a received visit; the row keeps the outcome (PROCESSED + visit, or FAILED + why). */
    private PartnerVisitImporter.Imported makeAskVisit(PartnerInboundVisit row) {
        PartnerVisitImporter.Imported imported = null;
        try {
            imported = importer.importVisit(row.getPartnerEncounterId(), row.getPatientId(), row.getPayload());
            row.setStatus(PartnerInboundVisit.PROCESSED);
            row.setEncounterId(imported.encounterId());
            row.setError(imported.skipped().isEmpty() ? null : cut("not taken: " + String.join("; ", imported.skipped())));
        } catch (Exception e) {
            LOG.warn("[PARTNER-IN] visit encounterId={} not added as an Ask visit: {}", row.getPartnerEncounterId(),
                    e.getMessage());
            row.setStatus(PartnerInboundVisit.FAILED);
            row.setError(cut(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        row.setProcessedAt(Instant.now());
        visits.saveAndFlush(row);
        return imported;
    }

    private static String cut(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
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

    private static Answer ok(PartnerInboundVisit visit, String message, PartnerVisitImporter.Imported imported) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("success", true);
        b.put("resultCode", 0);
        b.put("encounterId", visit.getPartnerEncounterId());
        b.put("patientId", visit.getPatientId());
        b.put("version", visit.getVersion());
        b.put("message", message);
        if (imported != null) {
            b.put("askEncounterId", imported.encounterId());
            b.put("askEncounterNumber", imported.encounterNumber());
            b.put("notTaken", imported.skipped());
        }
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

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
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
