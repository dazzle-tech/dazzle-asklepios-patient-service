package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientPayments;
import com.dazzle.asklepios.domain.enumeration.PaymentTypes;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientPaymentsRepository;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Coverage suggested in Payment for a follow up of a Follow Up Setup episode: the Coverage Type and patient
 * insurance of its completed previous visit. Only a suggestion; the user may pay otherwise, and then the
 * follow up is billed as a regular visit (FollowUpBillingPolicy#coverageMatches).
 */
@Service
public class FollowUpCoveragePolicy {

    private static final Set<TreatmentStatus> COMPLETED_VISIT_STATUSES =
            EnumSet.of(TreatmentStatus.COMPLETED, TreatmentStatus.DISCHARGED);

    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientPaymentsRepository patientPaymentsRepository;

    public FollowUpCoveragePolicy(
            PatientEncounterRepository patientEncounterRepository,
            PatientPaymentsRepository patientPaymentsRepository
    ) {
        this.patientEncounterRepository = patientEncounterRepository;
        this.patientPaymentsRepository = patientPaymentsRepository;
    }

    /**
     * Coverage Type and patient insurance of the completed previous visit of this follow up episode visit.
     * Uses the values saved on that visit, then its latest payment.
     */
    public Optional<InheritedVisitCoverage> coverageMatchingCompletedVisit(PatientEncounter encounter) {
        if (encounter == null
                || encounter.getFollowUpEpisodeId() == null
                || encounter.getFollowUpEncounter() == null
                || encounter.getFollowUpEncounter().getId() == null) {
            return Optional.empty();
        }

        return patientEncounterRepository.findById(encounter.getFollowUpEncounter().getId())
                .filter(previous -> COMPLETED_VISIT_STATUSES.contains(previous.getStatus()))
                .flatMap(this::coverageShownOnVisit);
    }

    private Optional<InheritedVisitCoverage> coverageShownOnVisit(PatientEncounter visit) {
        if (visit.getCoverageType() == BillingCoverageType.SELF_PAY) {
            return Optional.of(new InheritedVisitCoverage(visit.getId(), BillingCoverageType.SELF_PAY, null));
        }

        if (visit.getCoverageType() == BillingCoverageType.INSURANCE && visit.getPatientInsuranceId() != null) {
            return Optional.of(new InheritedVisitCoverage(
                    visit.getId(), BillingCoverageType.INSURANCE, visit.getPatientInsuranceId()));
        }

        return patientPaymentsRepository
                .findFirstByEncounterIdOrderByIdDesc(visit.getId())
                .flatMap(payment -> coverageFromPayment(visit.getId(), payment));
    }

    private Optional<InheritedVisitCoverage> coverageFromPayment(Long encounterId, PatientPayments payment) {
        if (payment == null || payment.getPaymentTypes() == null) {
            return Optional.empty();
        }

        if (payment.getPaymentTypes() == PaymentTypes.INSURANCE_PLAN
                && payment.getPlan() != null
                && payment.getPlan().getId() != null) {
            return Optional.of(new InheritedVisitCoverage(
                    encounterId, BillingCoverageType.INSURANCE, payment.getPlan().getId()));
        }

        if (payment.getPaymentTypes() == PaymentTypes.CASH) {
            return Optional.of(new InheritedVisitCoverage(encounterId, BillingCoverageType.SELF_PAY, null));
        }

        return Optional.empty();
    }

    public record InheritedVisitCoverage(
            Long previousEncounterId,
            BillingCoverageType coverageType,
            Long patientInsuranceId
    ) {
    }
}
