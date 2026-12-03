package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.FollowUpEpisode;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.repository.PatientDiagnosisRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PreAuthorizationRequestRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Claim side of the Follow Up Setup (insurance episodes only):
 * <ul>
 *   <li>CLAIM_MODE = SAME_EPISODE: the follow up claim is sent under the first visit NPHIES episode id.</li>
 *   <li>PRE_APPROVAL = REUSE_INDEX_APPROVAL: the approvals of the other episode visits are referenced.</li>
 *   <li>DIAGNOSIS = SAME_DIAGNOSIS: the follow up must carry at least one diagnosis of the first visit.</li>
 * </ul>
 */
@Service
public class FollowUpClaimPolicy {

    private static final Logger LOG = LoggerFactory.getLogger(FollowUpClaimPolicy.class);

    private final FollowUpBillingPolicy followUpBillingPolicy;
    private final PatientEncounterRepository encounterRepository;
    private final PatientDiagnosisRepository patientDiagnosisRepository;
    private final PreAuthorizationRequestRepository preAuthorizationRequestRepository;

    public FollowUpClaimPolicy(
            FollowUpBillingPolicy followUpBillingPolicy,
            PatientEncounterRepository encounterRepository,
            PatientDiagnosisRepository patientDiagnosisRepository,
            PreAuthorizationRequestRepository preAuthorizationRequestRepository
    ) {
        this.followUpBillingPolicy = followUpBillingPolicy;
        this.encounterRepository = encounterRepository;
        this.patientDiagnosisRepository = patientDiagnosisRepository;
        this.preAuthorizationRequestRepository = preAuthorizationRequestRepository;
    }

    private Optional<FollowUpBillingPolicy.FollowUpVisit> insuranceFollowUp(PatientEncounter encounter) {
        return followUpBillingPolicy.followUpVisit(encounter)
                .filter(visit -> "INSURANCE".equals(visit.episode().getBillingType()))
                .filter(visit -> followUpBillingPolicy.coverageMatches(
                        visit.episode(), encounter.getPatientInsuranceId()));
    }

    /**
     * The first visit (index) encounter whose NPHIES episode id this follow up claim should use, when the
     * episode links follow up claims to the first visit. Empty for visits outside an episode.
     */
    public Optional<PatientEncounter> sharedEpisodeIndexVisit(PatientEncounter encounter) {
        return insuranceFollowUp(encounter)
                .filter(visit -> "SAME_EPISODE".equals(
                        visit.episode().ruleOption(FollowUpBillingPolicy.RULE_CLAIM_MODE, "SAME_EPISODE")))
                .flatMap(visit -> encounterRepository.findById(visit.episode().getIndexEncounterId()));
    }

    /** Pre-authorization requests of the first visit, to read the episode id they were sent with. */
    public List<PreAuthorizationRequest> preAuthorizationsOf(Long encounterId) {
        return preAuthorizationRequestRepository.findByEncounterIdOrderByIdDesc(encounterId).stream()
                .filter(p -> !Boolean.TRUE.equals(p.getIsCancelled()))
                .toList();
    }

    /**
     * Approvals of the other visits of the episode that this follow up reuses (PRE_APPROVAL =
     * REUSE_INDEX_APPROVAL). Cancelled requests are left out; the caller keeps only usable ones.
     */
    public List<PreAuthorizationRequest> reusedApprovals(PatientEncounter encounter) {
        return insuranceFollowUp(encounter)
                .filter(visit -> "REUSE_INDEX_APPROVAL".equals(visit.episode().ruleOption(
                        FollowUpBillingPolicy.RULE_PRE_APPROVAL, "REUSE_INDEX_APPROVAL")))
                .map(visit -> followUpBillingPolicy.otherEpisodeVisits(visit.episode(), encounter.getId()).stream()
                        .flatMap(id -> preAuthorizationsOf(id).stream())
                        .toList())
                .orElse(List.of());
    }

    /**
     * DIAGNOSIS = SAME_DIAGNOSIS: rejects the claim when the follow up has diagnoses but none of them is a
     * diagnosis of the first visit. (A follow up without any diagnosis is rejected by the claim itself.)
     */
    public void requireSameDiagnosis(PatientEncounter encounter) {
        Optional<FollowUpBillingPolicy.FollowUpVisit> found = insuranceFollowUp(encounter)
                .filter(visit -> "SAME_DIAGNOSIS".equals(visit.episode().ruleOption(
                        FollowUpBillingPolicy.RULE_DIAGNOSIS, "NOT_REQUIRED")));
        if (found.isEmpty()) {
            return;
        }
        FollowUpEpisode episode = found.get().episode();

        Set<Long> followUpDiagnoses = diagnosisIds(encounter.getId());
        Set<Long> firstVisitDiagnoses = diagnosisIds(episode.getIndexEncounterId());
        if (followUpDiagnoses.isEmpty() || firstVisitDiagnoses.isEmpty()) {
            return;
        }
        if (followUpDiagnoses.stream().noneMatch(firstVisitDiagnoses::contains)) {
            LOG.warn("[FOLLOW_UP] Claim blocked: encounter {} has no diagnosis of first visit {} (episode {})",
                    encounter.getId(), episode.getIndexEncounterId(), episode.getId());
            throw new BadRequestAlertException(
                    "This follow up must have the same diagnosis as the first visit (Follow Up Setup). "
                            + "Add a diagnosis of the first visit or change the visit reason.",
                    "claim",
                    "followUp.diagnosis.mismatch");
        }
    }

    private Set<Long> diagnosisIds(Long encounterId) {
        return patientDiagnosisRepository.findByEncounterId(encounterId).stream()
                .map(PatientDiagnosis::getDiagnosisId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }
}
