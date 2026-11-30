package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.ICDTreeClient;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.enumeration.DiagnosisType;
import com.dazzle.asklepios.repository.PatientDiagnosisRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.service.dto.patientDiagnosis.PatientDiagnosisCreateDTO;
import com.dazzle.asklepios.service.dto.patientDiagnosis.PatientDiagnosisUpdateDTO;
import com.dazzle.asklepios.service.event.EncounterDiagnosesChangedEvent;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCause;

@Service
@Transactional
public class PatientDiagnosisService {

    private static final Logger LOG = LoggerFactory.getLogger(PatientDiagnosisService.class);

    private final PatientDiagnosisRepository patientDiagnosisRepository;
    private final PatientRepository patientRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final ICDTreeClient iCDTreeClient;
    private final ReopenSessionAuditContext reopenSessionAuditContext;
    private final ApplicationEventPublisher applicationEventPublisher;

    public PatientDiagnosisService(
            PatientDiagnosisRepository patientDiagnosisRepository,
            PatientRepository patientRepository,
            PatientEncounterRepository patientEncounterRepository, ICDTreeClient iCDTreeClient,
            ReopenSessionAuditContext reopenSessionAuditContext,
            ApplicationEventPublisher applicationEventPublisher) {
        this.patientDiagnosisRepository = patientDiagnosisRepository;
        this.patientRepository = patientRepository;
        this.patientEncounterRepository = patientEncounterRepository;
        this.iCDTreeClient = iCDTreeClient;
        this.reopenSessionAuditContext = reopenSessionAuditContext;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    public PatientDiagnosis create(PatientDiagnosisCreateDTO dto) {
        LOG.info("[CREATE] Request to create PatientDiagnosis payload={}", dto);

        Patient patient = patientRepository.findById(dto.patientId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Patient not found with id " + dto.patientId(),
                        "patient",
                        "notfound"
                ));

        PatientEncounter encounter = patientEncounterRepository.findById(dto.encounterId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Encounter not found with id " + dto.encounterId(),
                        "painAssessment",
                        "encounter.notfound"
                ));
        iCDTreeClient.existsICDDiagnosis(dto.diagnosisId());

        PatientDiagnosis entity = PatientDiagnosis.builder()
                .patient(patient)
                .encounterId(encounter.getId())
                .diagnosisId(dto.diagnosisId())
                .type(dto.type())
                .suspected(dto.suspected())
                .major(dto.major())
                .build();

        try {
            reopenSessionAuditContext.applyOpenSession(encounter.getId());
            PatientDiagnosis saved = patientDiagnosisRepository.saveAndFlush(entity);
            applicationEventPublisher.publishEvent(new EncounterDiagnosesChangedEvent(saved.getEncounterId()));
            return saved;

        } catch (DataIntegrityViolationException | JpaSystemException ex) {
            handleConstraintsOnCreateOrUpdate(ex);
            throw new BadRequestAlertException(
                    "Database constraint violated while saving patient diagnosis.",
                    "patientDiagnosis",
                    "db.constraint"
            );
        }
    }

    public PatientDiagnosis update(Long id, PatientDiagnosisUpdateDTO dto) {
        LOG.info("[UPDATE] Request to update PatientDiagnosis id={} payload={}", id, dto);

        PatientDiagnosis existing = patientDiagnosisRepository.findById(id)
                .orElseThrow(() -> new NotFoundAlertException(
                        "PatientDiagnosis not found with id " + id,
                        "patientDiagnosis",
                        "notfound"
                ));

        Long ownedEncounterId = existing.getEncounterId();
        Patient patient = patientRepository.findById(dto.patientId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Patient not found with id " + dto.patientId(),
                        "patient",
                        "notfound"
                ));
        PatientEncounter encounter = patientEncounterRepository.findById(dto.encounterId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Encounter not found with id " + dto.encounterId(),
                        "painAssessment",
                        "encounter.notfound"
                ));
        iCDTreeClient.existsICDDiagnosis(dto.diagnosisId());

        existing.setPatient(patient);
        existing.setEncounterId(encounter.getId());
        existing.setDiagnosisId(dto.diagnosisId());
        existing.setType(dto.type());
        existing.setSuspected(dto.suspected());
        existing.setMajor(dto.major());
        existing.setLastModifiedDate(Instant.now());

        try {
            reopenSessionAuditContext.applyOpenSession(ownedEncounterId);
            PatientDiagnosis saved = patientDiagnosisRepository.saveAndFlush(existing);
            publishDiagnosesChanged(ownedEncounterId, saved.getEncounterId());
            return saved;

        } catch (DataIntegrityViolationException | JpaSystemException ex) {
            handleConstraintsOnCreateOrUpdate(ex);
            throw new BadRequestAlertException(
                    "Database constraint violated while updating patient diagnosis.",
                    "patientDiagnosis",
                    "db.constraint"
            );
        }
    }

    @Transactional(readOnly = true)
    public Optional<PatientDiagnosis> findLatestByEncounterId(Long encounterId) {
        LOG.debug("[FIND LATEST] encounterId={}", encounterId);

        return patientDiagnosisRepository
                .findTopByEncounterIdOrderByCreatedDateDesc(encounterId);
    }

    @Transactional(readOnly = true)
    public Page<PatientDiagnosis> findByPatientId(Long patientId, Pageable pageable) {
        LOG.debug("[FIND PAGE] patientId={} pageable={}", patientId, pageable);
        return patientDiagnosisRepository.findByPatient_IdOrderByCreatedDateDesc(patientId, pageable);
    }

    /**
     * Lists a patient's diagnoses split by visit: {@code currentEncounter=true} returns those added in
     * {@code encounterId}, {@code false} returns those added in the patient's other (previous) encounters.
     */
    @Transactional(readOnly = true)
    public Page<PatientDiagnosis> findByPatientIdAndEncounter(
            Long patientId,
            Long encounterId,
            boolean currentEncounter,
            Pageable pageable
    ) {
        LOG.debug("[FIND PAGE] patientId={} encounterId={} currentEncounter={} pageable={}",
                patientId, encounterId, currentEncounter, pageable);
        return currentEncounter
                ? patientDiagnosisRepository.findByPatient_IdAndEncounterIdOrderByCreatedDateDesc(patientId, encounterId, pageable)
                : patientDiagnosisRepository.findByPatient_IdAndEncounterIdNotOrderByCreatedDateDesc(patientId, encounterId, pageable);
    }


    @Transactional(readOnly = true)
    public List<PatientDiagnosis> getByEncounterId(Long encounterId) {
        LOG.debug("[GET_DIAGNOSIS_BY_ENCOUNTER] encounterId={}", encounterId);
        return patientDiagnosisRepository.findByEncounterId(encounterId);
    }

    @Transactional(readOnly = true)
    public Optional<PatientDiagnosis> getPrimaryDiagnosisByEncounterId(Long encounterId) {
        LOG.debug("[GET_PRIMARY_DIAGNOSIS_BY_ENCOUNTER] encounterId={}", encounterId);

        return patientDiagnosisRepository
                .findByEncounterIdAndType(encounterId, DiagnosisType.PRIMARY);
    }

    public void hardDelete(Long id) {
        LOG.warn("[HARD_DELETE] Request to permanently delete PatientDiagnosis id={}", id);

        PatientDiagnosis entity = patientDiagnosisRepository.findById(id)
                .orElseThrow(() -> new NotFoundAlertException(
                        "PatientDiagnosis not found with id " + id,
                        "patientDiagnosis",
                        "notfound"
                ));

        Long encounterId = entity.getEncounterId();
        reopenSessionAuditContext.applyOpenSession(encounterId);
        patientDiagnosisRepository.delete(entity);
        applicationEventPublisher.publishEvent(new EncounterDiagnosesChangedEvent(encounterId));

        LOG.info("[HARD_DELETE] PatientDiagnosis deleted permanently id={}", id);
    }

    private void publishDiagnosesChanged(Long previousEncounterId, Long encounterId) {
        applicationEventPublisher.publishEvent(new EncounterDiagnosesChangedEvent(encounterId));
        if (previousEncounterId != null && !previousEncounterId.equals(encounterId)) {
            applicationEventPublisher.publishEvent(new EncounterDiagnosesChangedEvent(previousEncounterId));
        }
    }

    private void handleConstraintsOnCreateOrUpdate(RuntimeException exception) {
        Throwable root = getRootCause(exception);
        String message = (root != null ? root.getMessage() : exception.getMessage());

        LOG.error("DB ROOT CAUSE: {}", message, exception);

        String lower = (message != null ? message.toLowerCase() : "");

        if (lower.contains("fk_patient_diagnosis_patient")) {
            throw new BadRequestAlertException(
                    "Invalid patient_id (patient does not exist).",
                    "patientDiagnosis",
                    "fk.patient"
            );
        }

        if (lower.contains("fk_patient_diagnosis_icd_diagnosis")) {
            throw new BadRequestAlertException(
                    "Invalid diagnosis_id (diagnosis does not exist).",
                    "patientDiagnosis",
                    "fk.diagnosis"
            );
        }

        if (lower.contains("ux_patient_diagnosis_diag_type_flags_patient_encounter")) {
            throw new BadRequestAlertException(
                    "This diagnosis already exists for the same patient and encounter with the same attributes.",
                    "patientDiagnosis",
                    "duplicate"
            );
        }

        if (lower.contains("ux_patient_diagnosis_primary_per_encounter")) {
            throw new BadRequestAlertException(
                    "Only one PRIMARY diagnosis is allowed per encounter.",
                    "patientDiagnosis",
                    "primary.already.exists"
            );
        }

        if (lower.contains("not-null") || lower.contains("null value")) {
            throw new BadRequestAlertException(
                    "Required fields are missing.",
                    "patientDiagnosis",
                    "required.fields"
            );
        }

        throw new BadRequestAlertException(
                "Database constraint violated while saving patient diagnosis.",
                "patientDiagnosis",
                "db.constraint"
        );
    }

    @Transactional(readOnly = true)
    public boolean existsByEncounterId(Long encounterId) {
        LOG.debug("[EXISTS CHECK] encounterId={}", encounterId);

        return patientDiagnosisRepository.existsByEncounterId(encounterId);
    }

    public Set<PatientDiagnosis> findPrimaryByEncounterIds(List<Long> encounterIds) {
        return patientDiagnosisRepository
                .findDistinctByEncounterIdInAndType(encounterIds, DiagnosisType.PRIMARY);
    }
}
