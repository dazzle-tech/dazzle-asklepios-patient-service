package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.CoverageLetter;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientPayments;
import com.dazzle.asklepios.domain.enumeration.PaymentTypes;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.integration.waseel.service.EncounterInsuranceEligibilityService;
import com.dazzle.asklepios.integration.waseel.service.EncounterPreAuthorizationSyncService;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientPaymentsRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.billing.EncounterCoverageDTO;
import com.dazzle.asklepios.service.dto.billing.UpdateEncounterCoverageRequest;
import com.dazzle.asklepios.service.helper.InsuranceRegistrationGuard;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class EncounterCoverageService {

    private static final Logger LOG =
            LoggerFactory.getLogger(EncounterCoverageService.class);

    private static final String ENTITY_NAME = "encounterCoverage";

    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientPaymentsRepository patientPaymentsRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final EncounterPreAuthorizationSyncService encounterPreAuthorizationSyncService;
    private final FollowUpReviewDefaultServicePolicy followUpReviewDefaultServicePolicy;
    private final InsuranceRegistrationGuard insuranceRegistrationGuard;
    private final CoverageLetterBillingService coverageLetterBillingService;

    /**
     * Walk-in preview/prepare often send SELF_PAY as the form default.
     * If the encounter is already linked to a payer (insurance or coverage letter), keep that coverage.
     */
    @Transactional(readOnly = true)
    public PatientInsurance findLinkedInsurance(PatientEncounter encounter) {
        if (encounter == null
                || !BillingCoverageType.isPayerCovered(encounter.getCoverageType())
                || encounter.getPatientInsuranceId() == null
                || encounter.getPatient() == null
                || encounter.getPatient().getId() == null) {
            return null;
        }

        return patientInsuranceRepository
                .findByIdAndPatient_Id(
                        encounter.getPatientInsuranceId(),
                        encounter.getPatient().getId()
                )
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public EncounterCoverageDTO getEncounterCoverage(Long encounterId) {
        PatientEncounter encounter = getEncounter(encounterId);

        PatientPayments payment =
                patientPaymentsRepository
                        .findFirstByEncounterIdOrderByIdDesc(encounterId)
                        .orElse(null);

        BillingCoverageType coverageType;
        Long patientInsuranceId;
        PaymentTypes paymentTypes;
        Optional<FollowUpReviewDefaultServicePolicy.InheritedVisitCoverage> inheritedCoverage =
                followUpReviewDefaultServicePolicy.coverageMatchingCompletedVisit(encounter);
        if (inheritedCoverage.isPresent()) {
            coverageType = inheritedCoverage.get().coverageType();
            patientInsuranceId = inheritedCoverage.get().patientInsuranceId();
            paymentTypes = paymentTypeOf(coverageType);
        } else {
            coverageType = resolveCoverageType(encounter, payment);
            patientInsuranceId = resolvePatientInsuranceId(encounter, payment);
            paymentTypes = payment == null ? null : payment.getPaymentTypes();
        }
        boolean insuranceVisit = BillingCoverageType.isPayerCovered(coverageType);

        boolean hasPendingPreAuthorization =
                patientServiceAndProductRepository.existsByEncounterIdAndPreAuthorizationStatus(
                        encounterId,
                        PreAuthorizationStatus.PENDING_APPROVAL
                );

        return new EncounterCoverageDTO(
                encounterId,
                coverageType,
                patientInsuranceId,
                paymentTypes,
                insuranceVisit,
                hasPendingPreAuthorization,
                coverageType == BillingCoverageType.COVERAGE_LETTER
                        ? coverageLetterBillingService.findByAccountId(patientInsuranceId)
                                .map(CoverageLetter::getId)
                                .orElse(null)
                        : null
        );
    }

    private static PaymentTypes paymentTypeOf(BillingCoverageType coverageType) {
        if (coverageType == BillingCoverageType.INSURANCE) {
            return PaymentTypes.INSURANCE_PLAN;
        }
        if (coverageType == BillingCoverageType.SELF_PAY) {
            return PaymentTypes.CASH;
        }
        return null;
    }

    @Transactional
    public EncounterCoverageDTO setEncounterCoverage(
            Long encounterId,
            UpdateEncounterCoverageRequest request
    ) {
        PatientEncounter encounter = getEncounter(encounterId);
        UpdateEncounterCoverageRequest effectiveRequest =
                coverageRequestForFollowUp(encounter, request);
        validateCoverageRequest(encounter, effectiveRequest);

        encounter.setCoverageType(effectiveRequest.coverageType());
        encounter.setPatientInsuranceId(
                BillingCoverageType.isPayerCovered(effectiveRequest.coverageType())
                        ? effectiveRequest.patientInsuranceId()
                        : null
        );

        patientEncounterRepository.saveAndFlush(encounter);

        LOG.info(
                "[ENCOUNTER_COVERAGE] Saved encounterId={} coverageType={} patientInsuranceId={}",
                encounterId,
                effectiveRequest.coverageType(),
                encounter.getPatientInsuranceId()
        );

        if (effectiveRequest.coverageType() == BillingCoverageType.INSURANCE) {
            encounterPreAuthorizationSyncService.scheduleSyncAfterCommit(
                    encounterId,
                    BillingCoverageType.INSURANCE
            );
        }

        return getEncounterCoverage(encounterId);
    }

    @Transactional
    public void applyCoverageFromPayment(PatientEncounter encounter, PatientPayments payment) {
        if (encounter == null || payment == null || payment.getPaymentTypes() == null) {
            return;
        }

        BillingCoverageType coverageType =
                PaymentTypes.INSURANCE_PLAN.equals(payment.getPaymentTypes())
                        ? BillingCoverageType.INSURANCE
                        : BillingCoverageType.SELF_PAY;

        Long patientInsuranceId =
                coverageType == BillingCoverageType.INSURANCE && payment.getPlan() != null
                        ? payment.getPlan().getId()
                        : null;

        applyCoverage(encounter, coverageType, patientInsuranceId);
    }

    @Transactional
    public void applyCoverage(
            PatientEncounter encounter,
            BillingCoverageType coverageType,
            Long patientInsuranceId
    ) {
        if (encounter == null) {
            return;
        }

        Optional<FollowUpReviewDefaultServicePolicy.InheritedVisitCoverage> inheritedCoverage =
                followUpReviewDefaultServicePolicy.coverageMatchingCompletedVisit(encounter);
        if (inheritedCoverage.isPresent()) {
            coverageType = inheritedCoverage.get().coverageType();
            patientInsuranceId = inheritedCoverage.get().patientInsuranceId();
        }

        if (coverageType == null) {
            return;
        }

        UpdateEncounterCoverageRequest request =
                new UpdateEncounterCoverageRequest(coverageType, patientInsuranceId);

        validateCoverageRequest(encounter, request);

        encounter.setCoverageType(coverageType);
        encounter.setPatientInsuranceId(
                coverageType.isPayerCovered()
                        ? patientInsuranceId
                        : null
        );

        patientEncounterRepository.saveAndFlush(encounter);

        LOG.info(
                "[ENCOUNTER_COVERAGE] Applied encounterId={} coverageType={} patientInsuranceId={}",
                encounter.getId(),
                coverageType,
                encounter.getPatientInsuranceId()
        );
    }

    private UpdateEncounterCoverageRequest coverageRequestForFollowUp(
            PatientEncounter encounter,
            UpdateEncounterCoverageRequest request
    ) {
        return followUpReviewDefaultServicePolicy
                .coverageMatchingCompletedVisit(encounter)
                .map(inherited -> {
                    if (request.coverageType() != inherited.coverageType()
                            || !Objects.equals(
                                    request.patientInsuranceId(),
                                    inherited.patientInsuranceId()
                            )) {
                        LOG.info(
                                "[ENCOUNTER_COVERAGE] Follow-up within {} days of completed visit {}. "
                                        + "Keeping original coverageType={} patientInsuranceId={}",
                                FollowUpReviewDefaultServicePolicy.REVIEW_WINDOW_DAYS,
                                inherited.previousEncounterId(),
                                inherited.coverageType(),
                                inherited.patientInsuranceId()
                        );
                    }
                    return new UpdateEncounterCoverageRequest(
                            inherited.coverageType(),
                            inherited.patientInsuranceId()
                    );
                })
                .orElse(request);
    }

    private PatientEncounter getEncounter(Long encounterId) {
        return patientEncounterRepository.findById(encounterId)
                .orElseThrow(() -> new NotFoundAlertException(
                        "PatientEncounter not found with id " + encounterId,
                        "patientEncounter",
                        "id.notfound"
                ));
    }

    private BillingCoverageType resolveCoverageType(
            PatientEncounter encounter,
            PatientPayments payment
    ) {
        if (encounter.getCoverageType() != null) {
            return encounter.getCoverageType();
        }

        if (payment != null) {
            if (PaymentTypes.INSURANCE_PLAN.equals(payment.getPaymentTypes())) {
                return BillingCoverageType.INSURANCE;
            }
            if (PaymentTypes.CASH.equals(payment.getPaymentTypes())) {
                return BillingCoverageType.SELF_PAY;
            }
        }

        if (encounterInsuranceEligibilityService.shouldEvaluatePreAuthorization(encounter.getId())) {
            return BillingCoverageType.INSURANCE;
        }

        return BillingCoverageType.SELF_PAY;
    }

    private Long resolvePatientInsuranceId(
            PatientEncounter encounter,
            PatientPayments payment
    ) {
        if (encounter.getPatientInsuranceId() != null) {
            return encounter.getPatientInsuranceId();
        }

        if (payment != null
                && PaymentTypes.INSURANCE_PLAN.equals(payment.getPaymentTypes())
                && payment.getPlan() != null) {
            return payment.getPlan().getId();
        }

        return encounterInsuranceEligibilityService.resolveEncounterPatientInsuranceId(encounter.getId());
    }

    private void validateCoverageRequest(
            PatientEncounter encounter,
            UpdateEncounterCoverageRequest request
    ) {
        if (request.coverageType() == BillingCoverageType.COVERAGE_LETTER) {
            validateCoverageLetterRequest(encounter, request);
            return;
        }

        if (request.coverageType() == BillingCoverageType.INSURANCE) {
            if (request.patientInsuranceId() == null) {
                throw new BadRequestAlertException(
                        "patientInsuranceId is required when coverageType is INSURANCE",
                        ENTITY_NAME,
                        "patientInsuranceId.required"
                );
            }

            PatientInsurance insurance =
                    patientInsuranceRepository.findByIdAndPatient_Id(
                                    request.patientInsuranceId(),
                                    encounter.getPatient().getId()
                            )
                            .orElseThrow(() -> new NotFoundAlertException(
                                    "Patient insurance not found with id "
                                            + request.patientInsuranceId(),
                                    ENTITY_NAME,
                                    "patientInsurance.notfound"
                            ));
            if (insurance.isCoverageLetterAccount()) {
                throw new BadRequestAlertException(
                        "The selected coverage belongs to a coverage letter. Use coverage type COVERAGE_LETTER.",
                        ENTITY_NAME,
                        "patientInsurance.coverageLetter"
                );
            }
            insuranceRegistrationGuard.requireRegistrable(insurance);
        } else if (request.patientInsuranceId() != null) {
            throw new BadRequestAlertException(
                    "patientInsuranceId must be null when coverageType is SELF_PAY",
                    ENTITY_NAME,
                    "patientInsuranceId.notAllowed"
            );
        }
    }

    /**
     * A coverage letter visit must point at the coverage account of an active letter of the same
     * patient, valid on the visit date.
     */
    private void validateCoverageLetterRequest(
            PatientEncounter encounter,
            UpdateEncounterCoverageRequest request
    ) {
        if (request.patientInsuranceId() == null) {
            throw new BadRequestAlertException(
                    "A coverage letter is required when coverageType is COVERAGE_LETTER",
                    ENTITY_NAME,
                    "coverageLetter.required"
            );
        }

        CoverageLetter letter = coverageLetterBillingService
                .findByAccountId(request.patientInsuranceId())
                .filter(found -> Objects.equals(found.getPatientId(), encounter.getPatient().getId()))
                .orElseThrow(() -> new NotFoundAlertException(
                        "Coverage letter not found for coverage account " + request.patientInsuranceId(),
                        ENTITY_NAME,
                        "coverageLetter.notfound"
                ));

        LocalDate visitDate = encounter.getEncounterDate() != null
                ? encounter.getEncounterDate()
                : LocalDate.now();
        if (!coverageLetterBillingService.isInForce(letter, visitDate)) {
            throw new BadRequestAlertException(
                    "The coverage letter is cancelled or not valid on the visit date " + visitDate,
                    ENTITY_NAME,
                    "coverageLetter.notInForce"
            );
        }
    }
}
