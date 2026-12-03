package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.FollowUpSetupClient;
import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import com.dazzle.asklepios.domain.FollowUpEpisode;
import com.dazzle.asklepios.domain.PatientDiagnosis;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.repository.FollowUpEpisodeRepository;
import com.dazzle.asklepios.repository.PatientDiagnosisRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.repository.PreAuthorizationRequestRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class FollowUpClaimPolicyTest {

    private static final long INDEX_ID = 10L;
    private static final long FOLLOW_UP_ID = 11L;
    private static final long EPISODE_ID = 100L;

    @Mock PatientEncounterRepository encounterRepository;
    @Mock FollowUpEpisodeRepository episodeRepository;
    @Mock PatientServiceAndProductRepository itemRepository;
    @Mock FollowUpSetupClient followUpSetupClient;
    @Mock com.dazzle.asklepios.repository.PatientInsuranceRepository patientInsuranceRepository;
    @Mock PatientDiagnosisRepository diagnosisRepository;
    @Mock PreAuthorizationRequestRepository preAuthorizationRequestRepository;

    private FollowUpBillingPolicy billingPolicy;
    private FollowUpClaimPolicy claimPolicy;
    private PatientEncounter followUp;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        billingPolicy = new FollowUpBillingPolicy(
                encounterRepository, episodeRepository, itemRepository, followUpSetupClient, patientInsuranceRepository);
        claimPolicy = new FollowUpClaimPolicy(
                billingPolicy, encounterRepository, diagnosisRepository, preAuthorizationRequestRepository);

        PatientEncounter index = encounter(INDEX_ID, null, null);
        followUp = encounter(FOLLOW_UP_ID, EPISODE_ID, 1);
        // Billed to the first visit payor (3)
        followUp.setPatientInsuranceId(7L);
        PatientInsurance insurance = new PatientInsurance();
        insurance.setId(7L);
        insurance.setPayorId(3L);
        when(patientInsuranceRepository.findById(7L)).thenReturn(Optional.of(insurance));
        when(encounterRepository.findById(INDEX_ID)).thenReturn(Optional.of(index));
        when(encounterRepository.findById(FOLLOW_UP_ID)).thenReturn(Optional.of(followUp));
        when(encounterRepository.findAllByFollowUpEpisodeIdAndFollowUpNumberIsNotNullAndStatusNot(EPISODE_ID, TreatmentStatus.CANCELLED))
                .thenReturn(List.of(followUp));
    }

    private void rules(FollowUpSetupDTO.Rule... rules) {
        when(episodeRepository.findById(EPISODE_ID)).thenReturn(Optional.of(FollowUpEpisode.builder()
                .id(EPISODE_ID).patientId(1L).indexEncounterId(INDEX_ID).followUpSetupId(5L)
                .billingType("INSURANCE").payorId(3L).departmentId(20L)
                .indexVisitDate(LocalDate.now()).periodDays(14).maxFollowUps(2)
                .rules(List.of(rules)).visitTiers(List.of())
                .build()));
    }

    private static PatientEncounter encounter(long id, Long episodeId, Integer number) {
        PatientEncounter e = new PatientEncounter();
        e.setId(id);
        e.setEncounterNumber("E" + id);
        e.setFollowUpEpisodeId(episodeId);
        e.setFollowUpNumber(number);
        return e;
    }

    private static PatientDiagnosis diagnosis(long diagnosisId) {
        PatientDiagnosis d = new PatientDiagnosis();
        d.setDiagnosisId(diagnosisId);
        return d;
    }

    @Test
    void reusesAnItemApprovedInTheFirstVisit() {
        rules(new FollowUpSetupDTO.Rule("PRE_APPROVAL", "REUSE_INDEX_APPROVAL"));
        PatientServiceAndProduct approved = new PatientServiceAndProduct();
        approved.setEncounterId(INDEX_ID);
        approved.setBillingItemType(BillingItemTypes.PROCEDURE);
        approved.setProcedureId(77L);
        approved.setPreAuthorizationStatus(PreAuthorizationStatus.APPROVED);
        when(itemRepository.findByEncounterIdIn(any())).thenReturn(List.of(approved));

        assertThat(billingPolicy.hasReusableApproval(FOLLOW_UP_ID, BillingItemTypes.PROCEDURE, 77L)).isTrue();
        assertThat(billingPolicy.hasReusableApproval(FOLLOW_UP_ID, BillingItemTypes.PROCEDURE, 78L)).isFalse();
        assertThat(billingPolicy.hasReusableApproval(FOLLOW_UP_ID, BillingItemTypes.SERVICE, 77L)).isFalse();
    }

    @Test
    void newApprovalRequiredNeverReuses() {
        rules(new FollowUpSetupDTO.Rule("PRE_APPROVAL", "NEW_APPROVAL_REQUIRED"));

        assertThat(billingPolicy.hasReusableApproval(FOLLOW_UP_ID, BillingItemTypes.PROCEDURE, 77L)).isFalse();
    }

    @Test
    void sameEpisodeClaimPointsToTheFirstVisit() {
        rules(new FollowUpSetupDTO.Rule("CLAIM_MODE", "SAME_EPISODE"));
        assertThat(claimPolicy.sharedEpisodeIndexVisit(followUp)).get()
                .extracting(PatientEncounter::getId).isEqualTo(INDEX_ID);

        rules(new FollowUpSetupDTO.Rule("CLAIM_MODE", "SEPARATE_EPISODE"));
        assertThat(claimPolicy.sharedEpisodeIndexVisit(followUp)).isEmpty();
    }

    @Test
    void reusedApprovalsComeFromTheOtherVisitsAndSkipCancelled() {
        rules(new FollowUpSetupDTO.Rule("PRE_APPROVAL", "REUSE_INDEX_APPROVAL"));
        PreAuthorizationRequest active = new PreAuthorizationRequest();
        active.setPreAuthRefNo("REF-1");
        PreAuthorizationRequest cancelled = new PreAuthorizationRequest();
        cancelled.setPreAuthRefNo("REF-2");
        cancelled.setIsCancelled(true);
        when(preAuthorizationRequestRepository.findByEncounterIdOrderByIdDesc(INDEX_ID))
                .thenReturn(List.of(active, cancelled));

        assertThat(claimPolicy.reusedApprovals(followUp))
                .extracting(PreAuthorizationRequest::getPreAuthRefNo).containsExactly("REF-1");
    }

    @Test
    void sameDiagnosisRuleBlocksADifferentDiagnosis() {
        rules(new FollowUpSetupDTO.Rule("DIAGNOSIS", "SAME_DIAGNOSIS"));
        when(diagnosisRepository.findByEncounterId(INDEX_ID)).thenReturn(List.of(diagnosis(1), diagnosis(2)));

        when(diagnosisRepository.findByEncounterId(FOLLOW_UP_ID)).thenReturn(List.of(diagnosis(3)));
        assertThatThrownBy(() -> claimPolicy.requireSameDiagnosis(followUp))
                .isInstanceOf(BadRequestAlertException.class);

        when(diagnosisRepository.findByEncounterId(FOLLOW_UP_ID)).thenReturn(List.of(diagnosis(3), diagnosis(2)));
        assertThatCode(() -> claimPolicy.requireSameDiagnosis(followUp)).doesNotThrowAnyException();
    }

    @Test
    void diagnosisNotRequiredAllowsAnyDiagnosis() {
        rules(new FollowUpSetupDTO.Rule("DIAGNOSIS", "NOT_REQUIRED"));
        when(diagnosisRepository.findByEncounterId(INDEX_ID)).thenReturn(List.of(diagnosis(1)));
        when(diagnosisRepository.findByEncounterId(FOLLOW_UP_ID)).thenReturn(List.of(diagnosis(9)));

        assertThatCode(() -> claimPolicy.requireSameDiagnosis(followUp)).doesNotThrowAnyException();
    }
}
