package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.FollowUpSetupClient;
import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import com.dazzle.asklepios.domain.FollowUpEpisode;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.billing.DiscountType;
import com.dazzle.asklepios.repository.FollowUpEpisodeRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Billing side of the Follow Up Setup, read from the follow up episode snapshot of a visit:
 * <ul>
 *   <li>Consultation fee per follow up number (FULL / FREE / DISCOUNT) for the default services.</li>
 *   <li>Follow up discount of a specific service (setup with a service).</li>
 *   <li>PATIENT_SHARE (insurance): what the patient pays of the patient share on follow ups —
 *       see {@link PatientShareOption}.</li>
 * </ul>
 * The rules apply only to a follow up under the rules (see PatientEncounter#isUnderFollowUpRules) whose
 * coverage is the one of its first visit: cash, or an insurance of the same payor. A follow up paid otherwise
 * is billed as a regular visit. Other visits are not affected (all methods return the neutral answer).
 */
@Service
public class FollowUpBillingPolicy {

    private static final Logger LOG = LoggerFactory.getLogger(FollowUpBillingPolicy.class);
    private static final int MONEY_SCALE = 4;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public static final String RULE_PATIENT_SHARE = "PATIENT_SHARE";
    public static final String RULE_PRE_APPROVAL = "PRE_APPROVAL";
    public static final String RULE_CLAIM_MODE = "CLAIM_MODE";
    public static final String RULE_DIAGNOSIS = "DIAGNOSIS";

    private final PatientEncounterRepository encounterRepository;
    private final FollowUpEpisodeRepository episodeRepository;
    private final PatientServiceAndProductRepository itemRepository;
    private final FollowUpSetupClient followUpSetupClient;
    private final PatientInsuranceRepository patientInsuranceRepository;

    public FollowUpBillingPolicy(
            PatientEncounterRepository encounterRepository,
            FollowUpEpisodeRepository episodeRepository,
            PatientServiceAndProductRepository itemRepository,
            FollowUpSetupClient followUpSetupClient,
            PatientInsuranceRepository patientInsuranceRepository
    ) {
        this.encounterRepository = encounterRepository;
        this.episodeRepository = episodeRepository;
        this.itemRepository = itemRepository;
        this.followUpSetupClient = followUpSetupClient;
        this.patientInsuranceRepository = patientInsuranceRepository;
    }

    /**
     * Whether a visit paid with this coverage gets the episode rules: a cash episode needs a cash visit
     * (no insurance), an insurance episode an insurance of the same payor.
     */
    public boolean coverageMatches(FollowUpEpisode episode, Long patientInsuranceId) {
        if (!"INSURANCE".equals(episode.getBillingType())) {
            return patientInsuranceId == null;
        }
        return patientInsuranceId != null && patientInsuranceRepository.findById(patientInsuranceId)
                .map(insurance -> Objects.equals(insurance.getPayorId(), episode.getPayorId()))
                .orElse(false);
    }

    /** A follow up visit of an episode, with its episode. */
    public record FollowUpVisit(PatientEncounter encounter, FollowUpEpisode episode) {
        public int number() {
            return encounter.getFollowUpNumber() == null ? 0 : encounter.getFollowUpNumber();
        }
    }

    /** Discount to put on a priced item. */
    public record FollowUpDiscount(DiscountType type, BigDecimal value, String reason) {
    }

    // ------------------------------------------------------------------ lookup

    public Optional<FollowUpVisit> followUpVisit(PatientEncounter encounter) {
        if (encounter == null || !encounter.isUnderFollowUpRules()) {
            return Optional.empty();
        }
        return episodeRepository.findById(encounter.getFollowUpEpisodeId())
                .map(episode -> new FollowUpVisit(encounter, episode));
    }

    public Optional<FollowUpVisit> followUpVisit(Long encounterId) {
        if (encounterId == null) {
            return Optional.empty();
        }
        return encounterRepository.findById(encounterId).flatMap(this::followUpVisit);
    }

    // ------------------------------------------------------------------ consultation fee

    /** Consultation fee tier of this follow up (FULL when the setup has no tier for its number). */
    public FollowUpSetupDTO.VisitTier consultationTier(FollowUpVisit visit) {
        return visit.episode().getVisitTiers().stream()
                .filter(t -> t.visitNumber() != null && t.visitNumber() == visit.number())
                .findFirst()
                .orElse(new FollowUpSetupDTO.VisitTier(visit.number(), "FULL", null, null));
    }

    /**
     * Follow up discount for an item: the consultation tier for default services, otherwise the follow up
     * discount of the item's service (a follow up setup with that service).
     */
    public Optional<FollowUpDiscount> discountFor(PatientServiceAndProduct item) {
        if (item == null || item.getEncounterId() == null) {
            return Optional.empty();
        }
        Optional<FollowUpVisit> found = followUpVisit(item.getEncounterId())
                .filter(visit -> coverageMatches(visit.episode(), item.getPatientInsuranceId()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        FollowUpVisit visit = found.get();

        if (Boolean.TRUE.equals(item.getIsDefaultService())) {
            FollowUpSetupDTO.VisitTier tier = consultationTier(visit);
            if ("FREE".equals(tier.feeMode())) {
                return Optional.of(new FollowUpDiscount(DiscountType.PERCENTAGE, HUNDRED,
                        "Follow up #" + visit.number() + ": free consultation"));
            }
            if ("DISCOUNT".equals(tier.feeMode()) && tier.discountType() != null && tier.discountValue() != null) {
                return Optional.of(new FollowUpDiscount(DiscountType.valueOf(tier.discountType()),
                        tier.discountValue(), "Follow up #" + visit.number() + ": consultation discount"));
            }
            return Optional.empty();
        }

        if (item.getBillingItemType() == BillingItemTypes.SERVICE && item.getServiceId() != null) {
            FollowUpSetupDTO serviceSetup = resolveServiceSetup(visit.episode(), item.getServiceId());
            if (serviceSetup != null && serviceSetup.discountType() != null && serviceSetup.discountValue() != null) {
                return Optional.of(new FollowUpDiscount(DiscountType.valueOf(serviceSetup.discountType()),
                        serviceSetup.discountValue(), "Follow up service discount"));
            }
        }
        return Optional.empty();
    }

    private FollowUpSetupDTO resolveServiceSetup(FollowUpEpisode episode, Long serviceId) {
        try {
            ResponseEntity<FollowUpSetupDTO> response = followUpSetupClient.resolveForService(
                    episode.getBillingType(), episode.getPayorId(),
                    episode.getDepartmentId(), serviceId);
            return response == null ? null : response.getBody();
        } catch (RuntimeException ex) {
            // A missing discount must not stop billing; the item is priced without it
            LOG.warn("[FOLLOW_UP] Could not resolve the follow up discount of service {} (episode {})",
                    serviceId, episode.getId(), ex);
            return null;
        }
    }

    // ------------------------------------------------------------------ pre-approval

    /**
     * PRE_APPROVAL = REUSE_INDEX_APPROVAL: the same item (type + id) was already approved by the payer in
     * another visit of the episode, so this follow up does not ask for a new approval.
     */
    public boolean hasReusableApproval(Long encounterId, BillingItemTypes itemType, Long itemRefId) {
        if (itemType == null || itemRefId == null) {
            return false;
        }
        Optional<FollowUpVisit> found = followUpVisit(encounterId)
                .filter(visit -> "INSURANCE".equals(visit.episode().getBillingType()))
                .filter(visit -> coverageMatches(visit.episode(), visit.encounter().getPatientInsuranceId()))
                .filter(visit -> "REUSE_INDEX_APPROVAL".equals(
                        visit.episode().ruleOption(RULE_PRE_APPROVAL, "REUSE_INDEX_APPROVAL")));
        if (found.isEmpty()) {
            return false;
        }
        boolean approved = itemRepository.findByEncounterIdIn(otherEpisodeVisits(found.get().episode(), encounterId))
                .stream()
                .filter(item -> item.getPreAuthorizationStatus() == PreAuthorizationStatus.APPROVED)
                .filter(item -> item.getBillingItemType() == itemType)
                .anyMatch(item -> Objects.equals(itemRefId, refIdOf(item)));
        if (approved) {
            LOG.info("[FOLLOW_UP] Reusing the episode approval for {} {} on encounter {} (episode {})",
                    itemType, itemRefId, encounterId, found.get().episode().getId());
        }
        return approved;
    }

    /** Ids of the first visit and the other non-cancelled follow ups of the episode (not {@code encounterId}). */
    public List<Long> otherEpisodeVisits(FollowUpEpisode episode, Long encounterId) {
        List<Long> visits = new ArrayList<>();
        visits.add(episode.getIndexEncounterId());
        encounterRepository.findAllByFollowUpEpisodeIdAndFollowUpNumberIsNotNullAndStatusNot(
                        episode.getId(), TreatmentStatus.CANCELLED)
                .forEach(e -> visits.add(e.getId()));
        visits.removeIf(id -> Objects.equals(id, encounterId));
        return visits;
    }

    private static Long refIdOf(PatientServiceAndProduct item) {
        return switch (item.getBillingItemType()) {
            case PROCEDURE -> item.getProcedureId();
            case SERVICE -> item.getServiceId();
            case LABORATORY, RADIOLOGY, PATHOLOGY -> item.getDiagnosticTestId();
            case MEDICATION -> item.getBrandMedicationId();
            default -> null;
        };
    }

    // ------------------------------------------------------------------ patient share / max limit

    /**
     * Options of the PATIENT_SHARE rule. The max limit itself (most the patient pays) comes from the
     * patient's insurance; the rule says how follow up visits use it.
     */
    public enum PatientShareOption {
        /** Follow ups continue on the same max limit as the first visit (one balance for the episode). */
        SHARED_MAX_LIMIT,
        /** Every visit has its own full max limit. */
        MAX_LIMIT_PER_VISIT,
        /** The patient pays only on the first visit; follow ups have no patient share. */
        NO_PATIENT_SHARE;

        static PatientShareOption of(FollowUpEpisode episode) {
            String option = episode.ruleOption(RULE_PATIENT_SHARE, SHARED_MAX_LIMIT.name());
            for (PatientShareOption value : values()) {
                if (value.name().equals(option)) {
                    return value;
                }
            }
            return SHARED_MAX_LIMIT;
        }
    }

    /** Patient share option of an insurance follow up visit; empty for other visits. */
    private Optional<PatientShareOption> patientShareOption(Long encounterId, PatientInsurance insurance) {
        if (insurance == null || insurance.getId() == null) {
            return Optional.empty();
        }
        return followUpVisit(encounterId)
                .filter(visit -> "INSURANCE".equals(visit.episode().getBillingType()))
                .filter(visit -> Objects.equals(insurance.getPayorId(), visit.episode().getPayorId()))
                .map(visit -> PatientShareOption.of(visit.episode()));
    }

    /** NO_PATIENT_SHARE: the follow up visit, billed to its first visit payor, has no patient share. */
    public boolean waivesPatientShare(Long encounterId, PatientInsurance insurance) {
        return patientShareOption(encounterId, insurance).orElse(null) == PatientShareOption.NO_PATIENT_SHARE;
    }

    /**
     * SHARED_MAX_LIMIT: patient share already taken from the max limit by the OTHER visits of the episode
     * (first visit and other follow ups) under the same insurance. Zero otherwise.
     */
    public BigDecimal patientShareUsedByOtherEpisodeVisits(Long encounterId, PatientInsurance insurance) {
        BigDecimal zero = BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (insurance == null || insurance.getId() == null) {
            return zero;
        }
        if (patientShareOption(encounterId, insurance).orElse(null) != PatientShareOption.SHARED_MAX_LIMIT) {
            return zero;
        }
        FollowUpEpisode episode = followUpVisit(encounterId).orElseThrow().episode();

        List<Long> otherVisits = otherEpisodeVisits(episode, encounterId);
        if (otherVisits.isEmpty()) {
            return zero;
        }

        BigDecimal used = zero;
        for (PatientServiceAndProduct item : itemRepository.findByEncounterIdIn(otherVisits)) {
            if (!insurance.getId().equals(item.getPatientInsuranceId())
                    || Boolean.TRUE.equals(item.getIsExempted())
                    || item.isUncoveredCashItem()
                    || item.getPaymentStatus() == PaymentStatus.CANCELLED
                    || item.getPatientShareAmount() == null) {
                continue;
            }
            used = used.add(item.getPatientShareAmount().setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        }
        LOG.debug("[FOLLOW_UP] Episode {} shared max limit: other visits used {} (encounter {})",
                episode.getId(), used, encounterId);
        return used;
    }
}
