package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.domain.PartnerInboundVisit;
import com.dazzle.asklepios.integration.partner.PartnerInboundVisitService;
import com.dazzle.asklepios.repository.PartnerInboundVisitRepository;
import com.dazzle.asklepios.security.PartnerInboundKeyFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Visits from the partner hospital system.
 * <ul>
 *   <li>{@code POST /api/patient/integration/partner/visits}: the partner sends a visit. Authorized by
 *       {@link PartnerInboundKeyFilter} (X-Api-Key = PARTNER_INBOUND_API_KEY), not a bearer token.</li>
 *   <li>{@code GET /api/patient/partner/inbound-visits?patientId=}: the partner's visits of an Ask patient, and
 *       {@code GET /api/patient/partner/inbound-visits/{encounterId}}: one of them (usual user token).</li>
 * </ul>
 */
@RestController
public class PartnerInboundVisitController {

    private final PartnerInboundVisitService service;
    private final PartnerInboundVisitRepository visits;
    private final ObjectMapper objectMapper;

    public PartnerInboundVisitController(PartnerInboundVisitService service, PartnerInboundVisitRepository visits,
                                         ObjectMapper objectMapper) {
        this.service = service;
        this.visits = visits;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = PartnerInboundKeyFilter.VISITS_PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> receive(@RequestBody(required = false) String body,
                                                       @RequestParam(required = false) String encounterId,
                                                       @RequestParam(required = false) String patientId,
                                                       @RequestParam(required = false) String askPatientId) {
        PartnerInboundVisitService.Answer answer = service.receive(body, encounterId, patientId, askPatientId);
        return ResponseEntity.status(answer.status()).body(answer.body());
    }

    @GetMapping("/api/patient/partner/inbound-visits")
    public ResponseEntity<List<InboundVisitVM>> byPatient(@RequestParam Long patientId) {
        return ResponseEntity.ok(visits.findByPatientIdOrderByLastReceivedAtDesc(patientId).stream().map(this::vm).toList());
    }

    @GetMapping("/api/patient/partner/inbound-visits/{encounterId}")
    public ResponseEntity<InboundVisitVM> one(@PathVariable String encounterId) {
        return ResponseEntity.of(visits.findByPartnerEncounterId(encounterId).map(this::vm));
    }

    private InboundVisitVM vm(PartnerInboundVisit v) {
        JsonNode visit;
        try {
            visit = objectMapper.readTree(v.getPayload());
        } catch (Exception e) {
            visit = null;
        }
        return new InboundVisitVM(v.getPartnerEncounterId(), v.getPartnerPatientId(), v.getPatientId(), v.getVersion(),
                v.getStatus(), v.getReceivedAt(), v.getLastReceivedAt(), visit);
    }

    /** {@code encounterId}: the partner's visit id; {@code patientId}: the Ask patient (null when unknown). */
    public record InboundVisitVM(String encounterId, String partnerPatientId, Long patientId, int version, String status,
                                 Instant receivedAt, Instant lastReceivedAt, JsonNode visit) {}
}
