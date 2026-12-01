package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Looks up the same patient in Ask and in the partner hospital system, either way.
 * Internal use for now: the usual user token, like the other APIs. 404 = the partner has not accepted the patient yet.
 */
@RestController
@RequestMapping("/api/patient/partner-link")
@Transactional(readOnly = true)
public class PatientPartnerLinkController {

    private static final Logger LOG = LoggerFactory.getLogger(PatientPartnerLinkController.class);

    private final PatientPartnerLinkRepository linkRepository;

    public PatientPartnerLinkController(PatientPartnerLinkRepository linkRepository) {
        this.linkRepository = linkRepository;
    }

    /** Ask patient id → partner patient id. */
    @GetMapping("/by-patient/{patientId}")
    public ResponseEntity<PartnerLinkVM> byPatient(@PathVariable Long patientId) {
        LOG.debug("REST partner link by Ask patient id={}", patientId);
        return ResponseEntity.of(linkRepository.findByPatientId(patientId).map(PartnerLinkVM::of));
    }

    /** Partner patient id → Ask patient id. */
    @GetMapping("/by-partner/{partnerPatientId}")
    public ResponseEntity<PartnerLinkVM> byPartner(@PathVariable String partnerPatientId) {
        LOG.debug("REST partner link by partner patient id={}", partnerPatientId);
        return ResponseEntity.of(linkRepository.findFirstByPartnerPatientIdOrderByIdDesc(partnerPatientId.trim())
                .map(PartnerLinkVM::of));
    }

    public record PartnerLinkVM(Long patientId, String partnerPatientId, String registrationNumber, Instant lastSentAt) {
        static PartnerLinkVM of(PatientPartnerLink link) {
            return new PartnerLinkVM(link.getPatientId(), link.getPartnerPatientId(), link.getRegistrationNumber(),
                    link.getLastSentAt());
        }
    }
}
