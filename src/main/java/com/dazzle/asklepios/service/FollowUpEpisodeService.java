package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.FollowUpSetupClient;
import com.dazzle.asklepios.client.setup.PractitionerClient;
import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import com.dazzle.asklepios.client.setup.dto.PayorDTO;
import com.dazzle.asklepios.client.setup.dto.PractitionerDTO;
import com.dazzle.asklepios.domain.FollowUpEpisode;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.enumeration.EncounterReason;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.dazzle.asklepios.repository.FollowUpEpisodeRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.service.helper.PayorHelper;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * Links follow up visits to a {@link FollowUpEpisode} using the Follow Up Setup.
 * <p>
 * A follow up visit is booked by choosing a previous visit. That visit (or, if it is already a follow up,
 * the first visit of its episode) is the index visit. The setup is resolved from the index visit coverage
 * (cash / insurance payor) and department. When no setup applies, the visit keeps the legacy
 * follow up behaviour (no episode).
 * <p>
 * Checked here (at booking / opening): same department as the index visit, period (from the first or
 * the last visit), number of follow ups, and the practitioner rule. A follow up that meets them gets a
 * follow up number and billing applies the episode rules (patient share, pre-approval, claim, consultation
 * fee). One that does not is still saved as a follow up of the episode (medically it is one) but without
 * a number, so it is billed as a regular visit.
 */
@Service
@Transactional
public class FollowUpEpisodeService {

    private static final Logger LOG = LoggerFactory.getLogger(FollowUpEpisodeService.class);
    private static final String ENTITY_NAME = "followUpEpisode";

    public static final String RULE_PERIOD_START = "PERIOD_START";
    public static final String RULE_PRACTITIONER = "PRACTITIONER";

    private final PatientEncounterRepository encounterRepository;
    private final FollowUpEpisodeRepository episodeRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final FollowUpSetupClient followUpSetupClient;
    private final PractitionerClient practitionerClient;
    private final FollowUpBillingPolicy followUpBillingPolicy;
    private final PayorHelper payorHelper;
    private final EntityManager entityManager;

    public FollowUpEpisodeService(
            PatientEncounterRepository encounterRepository,
            FollowUpEpisodeRepository episodeRepository,
            PatientInsuranceRepository patientInsuranceRepository,
            FollowUpSetupClient followUpSetupClient,
            PractitionerClient practitionerClient,
            FollowUpBillingPolicy followUpBillingPolicy,
            PayorHelper payorHelper,
            EntityManager entityManager
    ) {
        this.encounterRepository = encounterRepository;
        this.episodeRepository = episodeRepository;
        this.patientInsuranceRepository = patientInsuranceRepository;
        this.followUpSetupClient = followUpSetupClient;
        this.practitionerClient = practitionerClient;
        this.followUpBillingPolicy = followUpBillingPolicy;
        this.payorHelper = payorHelper;
        this.entityManager = entityManager;
    }

    // ------------------------------------------------------------------ public API

    /**
     * Called before a new encounter is saved. For a FOLLOW_UP visit covered by a follow up setup it creates
     * (or joins) the episode. A visit within the rules gets its follow up number; a visit outside them
     * (period ended, all follow ups used, ...) joins the episode without a number and is billed as usual.
     */
    public void attachToEpisode(PatientEncounter encounter) {
        if (encounter.getEncounterReason() != EncounterReason.FOLLOW_UP
                || encounter.getFollowUpEncounter() == null
                || encounter.getFollowUpEncounter().getId() == null) {
            return;
        }

        PatientEncounter previous = findEncounter(encounter.getFollowUpEncounter().getId());
        // Serialise follow ups of the same index visit so two bookings cannot both take the last slot
        lockIndexVisit(indexEncounterIdOf(previous));

        LocalDate visitDate = encounter.getEncounterDate() != null ? encounter.getEncounterDate() : LocalDate.now();
        Evaluation evaluation = evaluate(
                previous.getId(), encounter.getDepartmentId(), encounter.getPractitionerId(), visitDate);
        FollowUpEligibility result = evaluation.result();

        if (result.status() == EligibilityStatus.NO_SETUP) {
            LOG.info("[FOLLOW_UP] No follow up setup applies. previousEncounterId={}", previous.getId());
            return;
        }

        FollowUpEpisode episode = episodeFor(evaluation);
        encounter.setFollowUpEpisodeId(episode.getId());
        if (result.status() == EligibilityStatus.ELIGIBLE) {
            encounter.setFollowUpNumber(result.followUpNumber());
            LOG.info("[FOLLOW_UP] Visit linked to episode={} as follow up #{} of {} (index encounter {})",
                    episode.getId(), result.followUpNumber(), result.maxFollowUps(), episode.getIndexEncounterId());
        } else {
            encounter.setFollowUpNumber(null);
            LOG.info("[FOLLOW_UP] Visit linked to episode={} outside the follow up rules ({}); billed as a regular visit",
                    episode.getId(), result.reason());
        }
    }

    /** The episode of the index visit: created, refreshed from the setup when unused, or as it stands. */
    private FollowUpEpisode episodeFor(Evaluation evaluation) {
        FollowUpEpisode episode = evaluation.episode();
        if (episode == null) {
            return episodeRepository.save(newEpisode(evaluation.index(), evaluation.setup()));
        }
        if (evaluation.setup() != null) {
            // Unused episode (no follow up under its rules): take the setup in force now
            applySetup(episode, evaluation.setup());
            LOG.info("[FOLLOW_UP] Episode {} had no follow up under its rules; rules refreshed from setup {}",
                    episode.getId(), evaluation.setup().id());
            return episodeRepository.save(episode);
        }
        return episode;
    }

    /**
     * Called before an updated encounter is saved. A visit that is no longer a follow up leaves its episode;
     * a follow up whose previous visit moved to another episode (or that has none yet) is linked again.
     * A follow up that stays in the same episode keeps its number.
     */
    public void syncAfterUpdate(PatientEncounter encounter) {
        boolean followUp = encounter.getEncounterReason() == EncounterReason.FOLLOW_UP
                && encounter.getFollowUpEncounter() != null
                && encounter.getFollowUpEncounter().getId() != null;
        if (followUp && encounter.getFollowUpEpisodeId() != null && staysInItsEpisode(encounter)) {
            return;
        }
        encounter.setFollowUpEpisodeId(null);
        encounter.setFollowUpNumber(null);
        if (followUp) {
            attachToEpisode(encounter);
        }
    }

    private boolean staysInItsEpisode(PatientEncounter encounter) {
        PatientEncounter previous = findEncounter(encounter.getFollowUpEncounter().getId());
        Long episodeId = encounter.getFollowUpEpisodeId();
        return episodeId.equals(previous.getFollowUpEpisodeId())
                || episodeRepository.findById(episodeId)
                        .map(episode -> episode.getIndexEncounterId().equals(previous.getId()))
                        .orElse(false);
    }

    /**
     * Follow up details of a visit for the Payment screen, for the coverage being chosen there (else the one
     * saved on the visit): whether the Follow Up Setup rules apply and, if not, why; its number, period and
     * consultation fee. Empty when the visit is not a follow up of a Follow Up Setup episode.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<FollowUpVisitInfo> visitInfo(
            Long encounterId, BillingCoverageType coverageType, Long patientInsuranceId) {
        PatientEncounter encounter = findEncounter(encounterId);
        if (encounter.getFollowUpEpisodeId() == null) {
            return java.util.Optional.empty();
        }
        BillingCoverageType coverage = coverageType != null ? coverageType : encounter.getCoverageType();
        Long insuranceId = coverage != BillingCoverageType.INSURANCE ? null
                : patientInsuranceId != null ? patientInsuranceId : encounter.getPatientInsuranceId();

        return episodeRepository.findById(encounter.getFollowUpEpisodeId()).map(episode -> {
            PatientEncounter index = findEncounter(episode.getIndexEncounterId());
            String firstVisitCoverage = coverageLabel(episode);
            String outsideRulesReason = null;
            if (!encounter.isUnderFollowUpRules()) {
                outsideRulesReason = outsideRulesReason(encounter);
            } else if (coverage != null && !followUpBillingPolicy.coverageMatches(episode, insuranceId)) {
                outsideRulesReason = "the coverage differs from the first visit (" + firstVisitCoverage + ")";
            }
            boolean underRules = outsideRulesReason == null;
            FollowUpSetupDTO.VisitTier fee = underRules
                    ? tierFor(episode.getVisitTiers(), encounter.getFollowUpNumber())
                    : null;
            return new FollowUpVisitInfo(
                    encounter.getId(),
                    episode.getId(),
                    index.getId(),
                    index.getEncounterNumber(),
                    episode.getIndexVisitDate(),
                    firstVisitCoverage,
                    underRules,
                    outsideRulesReason,
                    encounter.getFollowUpNumber(),
                    episode.getMaxFollowUps(),
                    episode.getPeriodDays(),
                    option(episode.getRules(), RULE_PERIOD_START, "INDEX_VISIT"),
                    episode.getBillingType(),
                    fee == null ? null : fee.feeMode(),
                    fee == null ? null : fee.discountType(),
                    fee == null ? null : fee.discountValue(),
                    underRules ? episode.getRules() : List.of());
        });
    }

    /**
     * Follow up details of a visit (see {@link #visitInfo}). underRules = false: billed as a regular visit
     * (outsideRulesReason says why: period ended, all follow ups used, different coverage, ...).
     */
    public record FollowUpVisitInfo(
            Long encounterId,
            Long episodeId,
            Long indexEncounterId,
            String indexEncounterNumber,
            LocalDate indexVisitDate,
            String firstVisitCoverage,
            boolean underRules,
            String outsideRulesReason,
            Integer followUpNumber,
            Integer maxFollowUps,
            Integer periodDays,
            String periodStart,
            String billingType,
            String feeMode,
            String feeDiscountType,
            BigDecimal feeDiscountValue,
            List<FollowUpSetupDTO.Rule> rules
    ) {
    }

    // ------------------------------------------------------------------ evaluation

    private Evaluation evaluate(Long previousEncounterId, Long departmentId, Long practitionerId, LocalDate visitDate) {
        PatientEncounter previous = findEncounter(previousEncounterId);

        FollowUpEpisode episode = null;
        PatientEncounter index = previous;
        if (previous.getFollowUpEpisodeId() != null) {
            episode = episodeRepository.findById(previous.getFollowUpEpisodeId()).orElse(null);
            if (episode != null) {
                index = findEncounter(episode.getIndexEncounterId());
            }
        } else {
            episode = episodeRepository.findByIndexEncounterId(previous.getId()).orElse(null);
        }

        int used = episode == null ? 0
                : (int) encounterRepository.countByFollowUpEpisodeIdAndFollowUpNumberIsNotNullAndStatusNot(
                        episode.getId(), TreatmentStatus.CANCELLED);

        // Rules: the episode snapshot while the episode is in use. A new episode, or one with no follow up under
        // its rules (all cancelled or outside the rules), takes the setup that applies to the index visit now.
        FollowUpSetupDTO setup = null;
        if (episode == null || used == 0) {
            setup = resolveSetup(index);
            if (setup == null) {
                return new Evaluation(FollowUpEligibility.noSetup(index.getId()), index, null, null);
            }
        }
        boolean fromSnapshot = setup == null;

        Long setupId = fromSnapshot ? episode.getFollowUpSetupId() : setup.id();
        int periodDays = fromSnapshot ? episode.getPeriodDays() : setup.periodDays();
        int maxFollowUps = fromSnapshot ? episode.getMaxFollowUps() : setup.maxFollowUps();
        List<FollowUpSetupDTO.Rule> rules = fromSnapshot ? episode.getRules() : nullSafe(setup.rules());
        List<FollowUpSetupDTO.VisitTier> tiers = fromSnapshot ? episode.getVisitTiers() : nullSafe(setup.visitTiers());
        String periodStartRule = option(rules, RULE_PERIOD_START, "INDEX_VISIT");
        String practitionerRule = option(rules, RULE_PRACTITIONER, "ANY_IN_DEPARTMENT");
        LocalDate indexDate = visitDateOf(index);
        LocalDate periodStart = indexDate;
        if ("LAST_VISIT".equals(periodStartRule) && episode != null) {
            periodStart = encounterRepository
                    .findFirstByFollowUpEpisodeIdAndFollowUpNumberIsNotNullAndStatusNotOrderByEncounterDateDescIdDesc(
                            episode.getId(), TreatmentStatus.CANCELLED)
                    .map(this::visitDateOf)
                    .orElse(indexDate);
        }
        LocalDate validUntil = periodStart.plusDays(periodDays);
        int followUpNumber = used + 1;

        FollowUpEligibility.Builder base = new FollowUpEligibility.Builder(index.getId())
                .episodeId(episode != null ? episode.getId() : null)
                .followUpSetupId(setupId)
                .followUpNumber(followUpNumber)
                .maxFollowUps(maxFollowUps)
                .usedFollowUps(used)
                .periodDays(periodDays)
                .periodStartDate(periodStart)
                .validUntil(validUntil)
                .fee(tierFor(tiers, followUpNumber))
                .rules(rules);

        String reason = null;
        if (index.getStatus() == TreatmentStatus.CANCELLED) {
            reason = "the first visit was cancelled";
        } else if (departmentId != null && !Objects.equals(departmentId, index.getDepartmentId())) {
            reason = "the follow up must be in the same department as the first visit";
        } else if (used >= maxFollowUps) {
            reason = "all " + maxFollowUps + " follow up(s) of this visit were already used";
        } else if (visitDate.isBefore(indexDate)) {
            reason = "the follow up date is before the first visit";
        } else if (visitDate.isAfter(validUntil)) {
            reason = "the follow up period (" + periodDays + " days) ended on " + validUntil;
        } else {
            reason = practitionerViolation(practitionerRule, index.getPractitionerId(), practitionerId);
        }

        FollowUpEligibility result = reason == null ? base.eligible() : base.notEligible(reason);
        return new Evaluation(result, index, episode, setup);
    }

    /** Message when the practitioner rule is broken; null when it holds or cannot be checked yet. */
    private String practitionerViolation(String rule, Long indexPractitionerId, Long practitionerId) {
        if (indexPractitionerId == null || practitionerId == null || indexPractitionerId.equals(practitionerId)) {
            return null;
        }
        if ("SAME_PRACTITIONER".equals(rule)) {
            return "the follow up must be with the same practitioner as the first visit";
        }
        if ("SAME_SPECIALTY".equals(rule)) {
            String first = specialtyOf(indexPractitionerId);
            String current = specialtyOf(practitionerId);
            if (first != null && current != null && !first.equalsIgnoreCase(current)) {
                return "the follow up must be with a practitioner of the same specialty (" + first + ")";
            }
        }
        return null;
    }

    private FollowUpSetupDTO resolveSetup(PatientEncounter index) {
        String billingType = "CASH";
        Long payorId = null;
        if (index.getCoverageType() == BillingCoverageType.INSURANCE && index.getPatientInsuranceId() != null) {
            PatientInsurance insurance = patientInsuranceRepository.findById(index.getPatientInsuranceId()).orElse(null);
            if (insurance != null) {
                billingType = "INSURANCE";
                payorId = insurance.getPayorId();
            }
        }
        ResponseEntity<FollowUpSetupDTO> response =
                followUpSetupClient.resolve(billingType, payorId, index.getDepartmentId());
        FollowUpSetupDTO setup = response == null ? null : response.getBody();
        LOG.debug("[FOLLOW_UP] resolve billingType={} payorId={} departmentId={} -> setup={}",
                billingType, payorId, index.getDepartmentId(), setup == null ? null : setup.id());
        return setup;
    }

    private FollowUpEpisode newEpisode(PatientEncounter index, FollowUpSetupDTO setup) {
        FollowUpEpisode episode = FollowUpEpisode.builder()
                .patientId(index.getPatient().getId())
                .indexEncounterId(index.getId())
                .departmentId(index.getDepartmentId())
                .indexVisitDate(visitDateOf(index))
                .build();
        applySetup(episode, setup);
        return episode;
    }

    /** Copies the setup in force into the episode snapshot. */
    private static void applySetup(FollowUpEpisode episode, FollowUpSetupDTO setup) {
        episode.setFollowUpSetupId(setup.id());
        episode.setBillingType(setup.billingType());
        episode.setPayorId(setup.payorId());
        episode.setPeriodDays(setup.periodDays());
        episode.setMaxFollowUps(setup.maxFollowUps());
        episode.setRules(nullSafe(setup.rules()));
        episode.setVisitTiers(nullSafe(setup.visitTiers()));
    }

    // ------------------------------------------------------------------ helpers

    /** Why a follow up linked to its episode has no follow up number (it was outside the rules when opened). */
    private String outsideRulesReason(PatientEncounter encounter) {
        LocalDate visitDate = encounter.getEncounterDate() != null ? encounter.getEncounterDate() : LocalDate.now();
        FollowUpEligibility result = evaluate(encounter.getFollowUpEncounter().getId(), encounter.getDepartmentId(),
                encounter.getPractitionerId(), visitDate).result();
        return result.reason() != null ? result.reason() : "it is outside the follow up rules";
    }

    /** "Cash" or "Insurance - <payor name>" for the coverage the episode rules belong to. */
    private String coverageLabel(FollowUpEpisode episode) {
        if (!"INSURANCE".equals(episode.getBillingType())) {
            return "Cash";
        }
        try {
            PayorDTO payor = payorHelper.findPayor(episode.getPayorId(), null);
            return "Insurance - " + (payor != null && payor.name() != null ? payor.name() : "payor " + episode.getPayorId());
        } catch (RuntimeException ex) {
            LOG.warn("[FOLLOW_UP] Could not load payor {} for the follow up message", episode.getPayorId(), ex);
            return "Insurance - payor " + episode.getPayorId();
        }
    }

    private Long indexEncounterIdOf(PatientEncounter previous) {
        if (previous.getFollowUpEpisodeId() == null) {
            return previous.getId();
        }
        return episodeRepository.findById(previous.getFollowUpEpisodeId())
                .map(FollowUpEpisode::getIndexEncounterId)
                .orElse(previous.getId());
    }

    private void lockIndexVisit(Long indexEncounterId) {
        entityManager
                .createNativeQuery("select cast(pg_advisory_xact_lock(hashtext(?1)) as text)")
                .setParameter(1, "follow_up_index:" + indexEncounterId)
                .getResultList();
    }

    private PatientEncounter findEncounter(Long id) {
        return encounterRepository.findById(id)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Encounter not found with id " + id, ENTITY_NAME, "encounter.notfound"));
    }

    private LocalDate visitDateOf(PatientEncounter encounter) {
        if (encounter.getEncounterDate() != null) {
            return encounter.getEncounterDate();
        }
        return encounter.getCreatedDate() != null
                ? encounter.getCreatedDate().atZone(ZoneId.systemDefault()).toLocalDate()
                : LocalDate.now();
    }

    private String specialtyOf(Long practitionerId) {
        try {
            PractitionerDTO practitioner = practitionerClient.getPractitioner(practitionerId);
            return practitioner == null ? null : practitioner.specialty();
        } catch (RuntimeException ex) {
            LOG.warn("[FOLLOW_UP] Could not load practitioner {} to check specialty", practitionerId, ex);
            return null;
        }
    }

    private static String option(List<FollowUpSetupDTO.Rule> rules, String ruleType, String defaultOption) {
        return rules.stream()
                .filter(r -> ruleType.equals(r.ruleType()))
                .map(FollowUpSetupDTO.Rule::ruleOption)
                .findFirst()
                .orElse(defaultOption);
    }

    private static FollowUpSetupDTO.VisitTier tierFor(List<FollowUpSetupDTO.VisitTier> tiers, int number) {
        return tiers.stream()
                .filter(t -> t.visitNumber() != null && t.visitNumber() == number)
                .findFirst()
                .orElse(new FollowUpSetupDTO.VisitTier(number, "FULL", null, null));
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private record Evaluation(
            FollowUpEligibility result, PatientEncounter index, FollowUpEpisode episode, FollowUpSetupDTO setup) {
    }

    // ------------------------------------------------------------------ result

    public enum EligibilityStatus { NO_SETUP, ELIGIBLE, NOT_ELIGIBLE }

    /**
     * Result shown at booking. NO_SETUP = no follow up setup applies (legacy behaviour).
     * fee = consultation fee of this follow up number (FULL / FREE / DISCOUNT).
     */
    public record FollowUpEligibility(
            EligibilityStatus status,
            String reason,
            Long indexEncounterId,
            Long episodeId,
            Long followUpSetupId,
            Integer followUpNumber,
            Integer maxFollowUps,
            Integer usedFollowUps,
            Integer periodDays,
            LocalDate periodStartDate,
            LocalDate validUntil,
            String feeMode,
            String feeDiscountType,
            BigDecimal feeDiscountValue,
            List<FollowUpSetupDTO.Rule> rules
    ) {
        static FollowUpEligibility noSetup(Long indexEncounterId) {
            return new FollowUpEligibility(EligibilityStatus.NO_SETUP, null, indexEncounterId,
                    null, null, null, null, null, null, null, null, null, null, null, List.of());
        }

        static final class Builder {
            private final Long indexEncounterId;
            private Long episodeId;
            private Long followUpSetupId;
            private Integer followUpNumber;
            private Integer maxFollowUps;
            private Integer usedFollowUps;
            private Integer periodDays;
            private LocalDate periodStartDate;
            private LocalDate validUntil;
            private FollowUpSetupDTO.VisitTier fee;
            private List<FollowUpSetupDTO.Rule> rules = List.of();

            Builder(Long indexEncounterId) { this.indexEncounterId = indexEncounterId; }
            Builder episodeId(Long v) { this.episodeId = v; return this; }
            Builder followUpSetupId(Long v) { this.followUpSetupId = v; return this; }
            Builder followUpNumber(Integer v) { this.followUpNumber = v; return this; }
            Builder maxFollowUps(Integer v) { this.maxFollowUps = v; return this; }
            Builder usedFollowUps(Integer v) { this.usedFollowUps = v; return this; }
            Builder periodDays(Integer v) { this.periodDays = v; return this; }
            Builder periodStartDate(LocalDate v) { this.periodStartDate = v; return this; }
            Builder validUntil(LocalDate v) { this.validUntil = v; return this; }
            Builder fee(FollowUpSetupDTO.VisitTier v) { this.fee = v; return this; }
            Builder rules(List<FollowUpSetupDTO.Rule> v) { this.rules = v; return this; }

            FollowUpEligibility eligible() { return build(EligibilityStatus.ELIGIBLE, null); }
            FollowUpEligibility notEligible(String reason) { return build(EligibilityStatus.NOT_ELIGIBLE, reason); }

            private FollowUpEligibility build(EligibilityStatus status, String reason) {
                return new FollowUpEligibility(status, reason, indexEncounterId, episodeId, followUpSetupId,
                        followUpNumber, maxFollowUps, usedFollowUps, periodDays, periodStartDate, validUntil,
                        fee == null ? null : fee.feeMode(),
                        fee == null ? null : fee.discountType(),
                        fee == null ? null : fee.discountValue(),
                        rules);
            }
        }
    }
}
