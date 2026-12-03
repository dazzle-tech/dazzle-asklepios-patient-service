package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.FollowUpSetupClient;
import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import com.dazzle.asklepios.domain.FollowUpEpisode;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.billing.DiscountType;
import com.dazzle.asklepios.repository.FollowUpEpisodeRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.InsuranceSplit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class FollowUpBillingPolicyTest {

    private static final long INDEX_ID = 10L;
    private static final long FOLLOW_UP_1 = 11L;
    private static final long FOLLOW_UP_2 = 12L;
    private static final long EPISODE_ID = 100L;
    private static final long INSURANCE_ID = 7L;

    @Mock PatientEncounterRepository encounterRepository;
    @Mock FollowUpEpisodeRepository episodeRepository;
    @Mock PatientServiceAndProductRepository itemRepository;
    @Mock FollowUpSetupClient followUpSetupClient;
    @Mock com.dazzle.asklepios.repository.PatientInsuranceRepository patientInsuranceRepository;

    private FollowUpBillingPolicy policy;
    private PatientInsurance insurance;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        policy = new FollowUpBillingPolicy(
                encounterRepository, episodeRepository, itemRepository, followUpSetupClient, patientInsuranceRepository);
        insurance = new PatientInsurance();
        insurance.setId(INSURANCE_ID);
        insurance.setPayorId(3L); // the payor of the episodes below
        when(patientInsuranceRepository.findById(INSURANCE_ID)).thenReturn(Optional.of(insurance));
    }

    private void episode(List<FollowUpSetupDTO.Rule> rules, List<FollowUpSetupDTO.VisitTier> tiers) {
        FollowUpEpisode episode = FollowUpEpisode.builder()
                .id(EPISODE_ID).patientId(1L).indexEncounterId(INDEX_ID).followUpSetupId(5L)
                .billingType("INSURANCE").payorId(3L).departmentId(20L)
                .indexVisitDate(LocalDate.now()).periodDays(14).maxFollowUps(2)
                .rules(rules).visitTiers(tiers)
                .build();
        when(episodeRepository.findById(EPISODE_ID)).thenReturn(Optional.of(episode));
        when(encounterRepository.findById(INDEX_ID)).thenReturn(Optional.of(encounter(INDEX_ID, null, null)));
        when(encounterRepository.findById(FOLLOW_UP_1)).thenReturn(Optional.of(encounter(FOLLOW_UP_1, EPISODE_ID, 1)));
        when(encounterRepository.findById(FOLLOW_UP_2)).thenReturn(Optional.of(encounter(FOLLOW_UP_2, EPISODE_ID, 2)));
        when(encounterRepository.findAllByFollowUpEpisodeIdAndFollowUpNumberIsNotNullAndStatusNot(EPISODE_ID, TreatmentStatus.CANCELLED))
                .thenReturn(List.of(encounter(FOLLOW_UP_1, EPISODE_ID, 1), encounter(FOLLOW_UP_2, EPISODE_ID, 2)));
    }

    private static PatientEncounter encounter(long id, Long episodeId, Integer number) {
        PatientEncounter e = new PatientEncounter();
        e.setId(id);
        e.setFollowUpEpisodeId(episodeId);
        e.setFollowUpNumber(number);
        return e;
    }

    private static PatientServiceAndProduct item(long encounterId, boolean defaultService, String patientShare) {
        PatientServiceAndProduct item = new PatientServiceAndProduct();
        item.setEncounterId(encounterId);
        item.setIsDefaultService(defaultService);
        item.setBillingItemType(BillingItemTypes.SERVICE);
        item.setServiceId(55L);
        item.setPatientInsuranceId(INSURANCE_ID);
        item.setPatientShareAmount(new BigDecimal(patientShare));
        return item;
    }

    @Test
    void consultationTierGivesTheFollowUpDiscount() {
        episode(List.of(), List.of(
                new FollowUpSetupDTO.VisitTier(1, "FREE", null, null),
                new FollowUpSetupDTO.VisitTier(2, "DISCOUNT", "PERCENTAGE", new BigDecimal("50"))));

        assertThat(policy.discountFor(item(FOLLOW_UP_1, true, "0")))
                .get().satisfies(d -> {
                    assertThat(d.type()).isEqualTo(DiscountType.PERCENTAGE);
                    assertThat(d.value()).isEqualByComparingTo("100");
                });
        assertThat(policy.discountFor(item(FOLLOW_UP_2, true, "0")))
                .get().satisfies(d -> assertThat(d.value()).isEqualByComparingTo("50"));
    }

    @Test
    void visitsOutsideAnEpisodeAreNotAffected() {
        episode(List.of(), List.of(new FollowUpSetupDTO.VisitTier(1, "FREE", null, null)));

        assertThat(policy.discountFor(item(INDEX_ID, true, "0"))).isEmpty();
        assertThat(policy.waivesPatientShare(INDEX_ID, insurance)).isFalse();
    }

    @Test
    void followUpOutsideTheRulesIsBilledAsARegularVisit() {
        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "NO_PATIENT_SHARE")),
                List.of(new FollowUpSetupDTO.VisitTier(1, "FREE", null, null)));
        long lateFollowUp = 13L;
        // Linked to the episode (medically a follow up) but without a number: outside the rules
        when(encounterRepository.findById(lateFollowUp)).thenReturn(Optional.of(encounter(lateFollowUp, EPISODE_ID, null)));

        assertThat(policy.discountFor(item(lateFollowUp, true, "0"))).isEmpty();
        assertThat(policy.waivesPatientShare(lateFollowUp, insurance)).isFalse();
        assertThat(policy.patientShareUsedByOtherEpisodeVisits(lateFollowUp, insurance)).isEqualByComparingTo("0");
    }

    @Test
    void serviceSetupDiscountAppliesToThatServiceOnly() {
        episode(List.of(), List.of());
        when(followUpSetupClient.resolveForService(any(), any(), anyLong(), eq(55L)))
                .thenReturn(ResponseEntity.ok(new FollowUpSetupDTO(9L, "INSURANCE", 3L, 14, 20L, 55L,
                        "FIXED_AMOUNT", new BigDecimal("30"), 2, true, List.of(), List.of())));

        assertThat(policy.discountFor(item(FOLLOW_UP_1, false, "0")))
                .get().satisfies(d -> {
                    assertThat(d.type()).isEqualTo(DiscountType.FIXED_AMOUNT);
                    assertThat(d.value()).isEqualByComparingTo("30");
                });
    }

    @Test
    void sharedBalanceCountsWhatTheOtherEpisodeVisitsUsed() {
        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "SHARED_MAX_LIMIT")), List.of());
        PatientServiceAndProduct otherInsurance = item(INDEX_ID, false, "500");
        otherInsurance.setPatientInsuranceId(99L);
        when(itemRepository.findByEncounterIdIn(any())).thenReturn(List.of(
                item(INDEX_ID, true, "40"),
                item(FOLLOW_UP_1, false, "25"),
                otherInsurance));

        // Follow up #2: first visit 40 + follow up #1 25; another insurance is ignored
        assertThat(policy.patientShareUsedByOtherEpisodeVisits(FOLLOW_UP_2, insurance)).isEqualByComparingTo("65");

        // A max limit of 100 leaves 35 for this visit
        VisitMaxLimitTracker tracker = VisitMaxLimitTracker.withConsumed(new BigDecimal("100"), new BigDecimal("65"));
        InsuranceSplit split = tracker.consume(
                new InsuranceSplit(new BigDecimal("50"), new BigDecimal("150")), new BigDecimal("200"));
        assertThat(split.patientShare()).isEqualByComparingTo("35");
        assertThat(split.insuranceShare()).isEqualByComparingTo("165");
    }

    @Test
    void perVisitLimitIgnoresTheOtherVisits() {
        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "MAX_LIMIT_PER_VISIT")), List.of());

        assertThat(policy.patientShareUsedByOtherEpisodeVisits(FOLLOW_UP_2, insurance)).isEqualByComparingTo("0");
    }

    @Test
    void noPatientShareOnFollowUps() {
        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "NO_PATIENT_SHARE")), List.of());

        assertThat(policy.waivesPatientShare(FOLLOW_UP_1, insurance)).isTrue();

        VisitMaxLimitTracker waived = VisitMaxLimitTracker.waived();
        InsuranceSplit split = waived.consume(
                new InsuranceSplit(new BigDecimal("20"), new BigDecimal("80")), new BigDecimal("100"));
        assertThat(waived.hasLimit()).isTrue();
        assertThat(split.patientShare()).isEqualByComparingTo("0");
        assertThat(split.insuranceShare()).isEqualByComparingTo("100");
    }

    @Test
    void sharedMaxLimitIsTheDefaultAndNoPatientShareUsesNoBalance() {
        // No PATIENT_SHARE rule in the snapshot = continue on the same max limit
        episode(List.of(), List.of());
        when(itemRepository.findByEncounterIdIn(any())).thenReturn(List.of(item(INDEX_ID, true, "60")));
        assertThat(policy.patientShareUsedByOtherEpisodeVisits(FOLLOW_UP_1, insurance)).isEqualByComparingTo("60");
        assertThat(policy.waivesPatientShare(FOLLOW_UP_1, insurance)).isFalse();

        // Max limit 100, first visit took 60: the follow up pays at most 40 of its 50
        InsuranceSplit split = VisitMaxLimitTracker.withConsumed(new BigDecimal("100"), new BigDecimal("60"))
                .consume(new InsuranceSplit(new BigDecimal("50"), new BigDecimal("150")), new BigDecimal("200"));
        assertThat(split.patientShare()).isEqualByComparingTo("40");

        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "NO_PATIENT_SHARE")), List.of());
        assertThat(policy.patientShareUsedByOtherEpisodeVisits(FOLLOW_UP_1, insurance)).isEqualByComparingTo("0");
    }

    @Test
    void aFollowUpPaidWithAnotherCoverageIsBilledAsARegularVisit() {
        episode(List.of(new FollowUpSetupDTO.Rule("PATIENT_SHARE", "NO_PATIENT_SHARE")),
                List.of(new FollowUpSetupDTO.VisitTier(1, "FREE", null, null)));

        // Cash this time, while the first visit was insurance (payor 3)
        PatientServiceAndProduct cashItem = item(FOLLOW_UP_1, true, "0");
        cashItem.setPatientInsuranceId(null);
        assertThat(policy.discountFor(cashItem)).isEmpty();

        // Another payor's insurance
        PatientInsurance otherPayor = new PatientInsurance();
        otherPayor.setId(99L);
        otherPayor.setPayorId(8L);
        when(patientInsuranceRepository.findById(99L)).thenReturn(Optional.of(otherPayor));
        PatientServiceAndProduct otherPayorItem = item(FOLLOW_UP_1, true, "0");
        otherPayorItem.setPatientInsuranceId(99L);
        assertThat(policy.discountFor(otherPayorItem)).isEmpty();
        assertThat(policy.waivesPatientShare(FOLLOW_UP_1, otherPayor)).isFalse();

        // The first visit payor: the rules apply
        assertThat(policy.discountFor(item(FOLLOW_UP_1, true, "0"))).isPresent();
        assertThat(policy.waivesPatientShare(FOLLOW_UP_1, insurance)).isTrue();
    }

    @Test
    void zeroMaxLimitStaysUnbounded() {
        assertThat(VisitMaxLimitTracker.of(BigDecimal.ZERO).hasLimit()).isFalse();
        assertThat(VisitMaxLimitTracker.withConsumed(null, BigDecimal.TEN).hasLimit()).isFalse();
    }
}
