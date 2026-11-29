package com.dazzle.asklepios.service;

import com.dazzle.asklepios.integration.partner.PatientUpdatedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.dazzle.asklepios.domain.NextOfKin;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.repository.NextOfKinRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.service.dto.nextofkin.NextOfKinCreateDTO;
import com.dazzle.asklepios.service.dto.nextofkin.NextOfKinUpdateDTO;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class NextOfKinService {

    private static final Logger LOG = LoggerFactory.getLogger(NextOfKinService.class);

    private final NextOfKinRepository nextOfKinRepository;
    private final PatientRepository patientRepository;
    private final ApplicationEventPublisher eventPublisher;

    public NextOfKinService(NextOfKinRepository nextOfKinRepository, PatientRepository patientRepository,
                            ApplicationEventPublisher eventPublisher) {
        this.nextOfKinRepository = nextOfKinRepository;
        this.patientRepository = patientRepository;
        this.eventPublisher = eventPublisher;
    }

    public NextOfKin create(NextOfKinCreateDTO dto) {
        LOG.debug("Request to create NextOfKin : {}", dto);

        Patient patient = patientRepository.findById(dto.patientId())
                .orElseThrow(() -> new BadRequestAlertException(
                        "Patient not found with id " + dto.patientId(),
                        "patient",
                        "notfound"
                ));

        NextOfKin nextOfKin = NextOfKin.builder()
                .patient(patient)
                .name(dto.name())
                .relationship(dto.relationship())
                .address(dto.address())
                .email(dto.email())
                .mobileNumber(dto.mobileNumber())
                .telephone(dto.telephone())
                .internationalNumber(dto.internationalNumber())
                .landlineNumber(dto.landlineNumber())
                .build();

        NextOfKin saved = nextOfKinRepository.save(nextOfKin);
        // Sent to the partner hospital system after the transaction commits (integration.partner.PartnerPatientSender).
        eventPublisher.publishEvent(new PatientUpdatedEvent(patient.getId()));
        return saved;
    }

    public NextOfKin update(Long id,NextOfKinUpdateDTO dto) {
        LOG.debug("Request to update NextOfKin : {}", dto);

        NextOfKin existing = nextOfKinRepository.findById(id)
                .orElseThrow(() -> new BadRequestAlertException(
                        "NextOfKin not found with id " + id,
                        "nextOfKin",
                        "notfound"
                ));



        existing.setName(dto.name());
        existing.setRelationship(dto.relationship());
        existing.setAddress(dto.address());
        existing.setEmail(dto.email());
        existing.setMobileNumber(dto.mobileNumber());
        existing.setTelephone(dto.telephone());
        existing.setInternationalNumber(dto.internationalNumber());
        existing.setLandlineNumber(dto.landlineNumber());

        NextOfKin saved = nextOfKinRepository.save(existing);
        // Sent to the partner hospital system after the transaction commits (integration.partner.PartnerPatientSender).
        eventPublisher.publishEvent(new PatientUpdatedEvent(saved.getPatient().getId()));
        return saved;
    }

    @Transactional(readOnly = true)
    public List<NextOfKin> findByPatient(Long patientId) {
        LOG.debug("Request to get NextOfKin by patientId={}", patientId);
        return nextOfKinRepository.findByPatientId(patientId);
    }

    public void delete(Long id) {
        LOG.debug("Request to delete NextOfKin id={}", id);
        Long patientId = nextOfKinRepository.findById(id).map(k -> k.getPatient().getId()).orElse(null);
        nextOfKinRepository.deleteById(id);
        if (patientId != null) {
            // Sent to the partner hospital system after the transaction commits (integration.partner.PartnerPatientSender).
            eventPublisher.publishEvent(new PatientUpdatedEvent(patientId));
        }
    }
}
