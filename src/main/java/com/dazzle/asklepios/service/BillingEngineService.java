package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.dto.BillingPricingResolveRequest;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.domain.enumeration.PatientActivityType;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.dazzle.asklepios.domain.enumeration.billing.BillingEventType;
import com.dazzle.asklepios.domain.enumeration.billing.BillingTrigger;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.domain.enumeration.billing.DiscountApplicableOn;
import com.dazzle.asklepios.domain.enumeration.billing.TaxApplicableOn;
import com.dazzle.asklepios.integration.waseel.service.EncounterPreAuthorizationSyncService;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.billing.BillingCancellationRequest;
import com.dazzle.asklepios.service.dto.billing.BillingCancellationResult;
import com.dazzle.asklepios.service.dto.billing.BillingCheckoutRequest;
import com.dazzle.asklepios.service.dto.billing.BillingCheckoutResult;
import com.dazzle.asklepios.service.dto.billing.BillingOperationResult;
import com.dazzle.asklepios.service.dto.billing.BillingPricingInput;
import com.dazzle.asklepios.service.dto.billing.BillingRefundRequest;
import com.dazzle.asklepios.service.dto.billing.BillingRefundResult;
import com.dazzle.asklepios.service.dto.billing.BillingRefundReversalRequest;
import com.dazzle.asklepios.service.dto.billing.BillingRefundReversalResult;
import com.dazzle.asklepios.service.dto.billing.BillingRuleResolveResponse;
import com.dazzle.asklepios.service.dto.billing.ResolvedBillingPrice;
import com.dazzle.asklepios.service.helper.NphiesPayerHelper;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class BillingEngineService {

    private static final Logger LOG =
            LoggerFactory.getLogger(
                    BillingEngineService.class
            );

    private static final String ENTITY_NAME =
            "billingEngine";

    private final PatientServiceAndProductRepository
            patientServiceAndProductRepository;

    private final PatientInsuranceRepository patientInsuranceRepository;

    private final PatientEncounterRepository patientEncounterRepository;

    private final PatientRepository patientRepository;

    private final SetupBillingRuleService
            setupBillingRuleService;

    private final CatalogBillingRuleLookupService
            catalogBillingRuleLookupService;

    private final BillingTriggerMatcher
            billingTriggerMatcher;

    private final SetupBillingPricingService
            setupBillingPricingService;

    private final NphiesPayerHelper nphiesPayerHelper;

    private final BillingPricingInputFactory
            billingPricingInputFactory;

    private final EncounterCoverageService encounterCoverageService;

    private final InsurancePatientShareCalculator
            insurancePatientShareCalculator;

    /*
     * All local financial transactions are orchestrated
     * through BillingTransactionService.
     */
    private final BillingTransactionService
            billingTransactionService;

    private final BillingChargeService
            billingChargeService;

    private final DiagnosticChargeTimingService
            diagnosticChargeTimingService;

    private final EncounterPreAuthorizationSyncService
            encounterPreAuthorizationSyncService;

    private final com.dazzle.asklepios.client.setup.PriceListSetupClient
            priceListSetupClient;
    private final PatientActivityService patientActivityService;

    /*
     * ============================================================
     * MAIN BILLING PROCESS
     * ============================================================
     */

    /**
     * Main billing entry point for one patient service/product.
     *
     * Setup Service calls happen before the local financial
     * transaction begins.
     *
     * Pricing resolution order:
     *
     * 1. If insurance eligibility is not in-force, Self-Pay Price List.
     * 2. Applicable active Price List for the coverage type.
     * 3. Setup item base-price fallback.
     * 4. Error if no valid price exists.
     */
    public BillingOperationResult process(
            Long patientServiceProductId,
            BillingEventType eventType,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                eventType,
                facilityId,
                requestId,
                false
        );
    }

    public BillingOperationResult process(
            Long patientServiceProductId,
            BillingEventType eventType,
            Long facilityId,
            String requestId,
            boolean skipAdvanceReservation
    ) {
        validateInput(
                patientServiceProductId,
                eventType,
                facilityId,
                requestId
        );

        LOG.info(
                "[PROCESS] Billing started "
                        + "pspId={} eventType={} "
                        + "facilityId={} requestId={}",
                patientServiceProductId,
                eventType,
                facilityId,
                requestId
        );

        PatientServiceAndProduct item =
                findPatientServiceProduct(
                        patientServiceProductId
                );

        validatePatientItem(item);

        /*
         * An exempted item is still processed.
         *
         * It must produce:
         *
         * - pricing snapshot
         * - charge line
         * - exemption audit record
         *
         * It is not skipped.
         */
        BillingRuleResolveResponse billingRule =
                resolveBillingRule(
                        item
                );

        validateBillingRule(
                item,
                billingRule
        );

        boolean triggerMatches =
                billingTriggerMatcher.matches(
                        billingRule.billingTrigger(),
                        eventType
                );

        if (!triggerMatches
                && eventType == BillingEventType.ITEM_ORDERED
                && DiagnosticChargeTimingService.isWorkflowTrigger(
                        billingRule.billingTrigger()
                )
                && !diagnosticChargeTimingService.paymentApplies(
                        item,
                        billingRule
                )) {
            triggerMatches = true;
        }

        if (!triggerMatches) {
            LOG.info(
                    "[PROCESS] Billing skipped because trigger "
                            + "does not match "
                            + "pspId={} configuredTrigger={} "
                            + "eventType={}",
                    item.getId(),
                    billingRule.billingTrigger(),
                    eventType
            );

            return BillingOperationResult.skipped(
                    item.getId(),
                    "Configured billing trigger "
                            + billingRule.billingTrigger()
                            + " does not match event "
                            + eventType
            );
        }

        Long sourceId =
                resolveSourceId(
                        item
                );

        Long payerId =
                resolvePayerId(
                        item
                );

        if (resolveCoverageType(item) == BillingCoverageType.INSURANCE
                && payerId == null) {
            LOG.warn(
                    "[PROCESS] Insurance item missing payer — "
                            + "pricing will fall back to default setup. "
                            + "pspId={} encounterId={}",
                    item.getId(),
                    item.getEncounterId()
            );
        }

        BillingPricingResolveRequest pricingRequest =
                buildPricingRequest(
                        item,
                        facilityId,
                        sourceId,
                        payerId,
                        null,
                        null
                );

        /*
         * Resolution order:
         *
         * Price List
         *     ↓ when no applicable item exists
         * Setup item base price
         *     ↓ when no valid base price exists
         * Error
         */
        ResolvedBillingPrice resolvedPrice =
                setupBillingPricingService
                        .resolveOrFallback(
                                pricingRequest
                        );

        resolvedPrice = applyUomPriceFactor(item, resolvedPrice);

        validateResolvedPricing(
                item,
                resolvedPrice
        );

        BillingPricingInput pricingInput =
                billingPricingInputFactory.create(
                        item,
                        resolvedPrice
                );

        /*
         * Local database transaction begins inside
         * BillingTransactionService.
         */
        BillingOperationResult result =
                billingTransactionService
                        .createPatientItemBilling(
                                item.getId(),
                                billingRule,
                                pricingInput,
                                eventType,
                                requestId.trim(),
                                skipAdvanceReservation
                        );

        LOG.info(
                "[PROCESS] Billing completed "
                        + "pspId={} chargeId={} "
                        + "chargeLineId={} netAmount={} "
                        + "priceSource={} processed={}",
                result.patientServiceProductId(),
                result.chargeId(),
                result.chargeLineId(),
                result.netAmount(),
                resolvedPrice.priceSource(),
                result.processed()
        );

        submitPreAuthorizationAfterBilling(item.getEncounterId(), result);
        lockVisitTypeAfterUse(resolvedPrice, result);

        return result;
    }

    /*
     * ============================================================
     * BILLING EVENT SHORTCUTS
     * ============================================================
     */

    /**
     * Called when a default service is added while creating
     * an encounter.
     */
    public BillingOperationResult onEncounterCreated(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.ENCOUNTER_CREATED,
                facilityId,
                requestId
        );
    }

    /**
     * Resolves pricing from the applicable price list or setup fallback
     * without creating charge lines. Used for pre-prepare price previews.
     */
    public ResolvedBillingPrice resolvePricing(
            PatientServiceAndProduct item,
            Long facilityId
    ) {
        return resolvePricing(item, facilityId, null, null);
    }

    /**
     * Resolves pricing with an optional coverage override (e.g. cash payment on
     * an encounter that still carries insurance metadata).
     */
    public ResolvedBillingPrice resolvePricing(
            PatientServiceAndProduct item,
            Long facilityId,
            BillingCoverageType coverageOverride
    ) {
        return resolvePricing(item, facilityId, coverageOverride, null);
    }

    public ResolvedBillingPrice resolvePricing(
            PatientServiceAndProduct item,
            Long facilityId,
            BillingCoverageType coverageOverride,
            Boolean patientCitizen
    ) {
        validatePatientItem(item);

        Long sourceId = resolveSourceId(item);
        Long payerId = coverageOverride == BillingCoverageType.SELF_PAY
                ? null
                : resolvePayerId(item);

        BillingPricingResolveRequest pricingRequest =
                buildPricingRequest(
                        item,
                        facilityId,
                        sourceId,
                        payerId,
                        coverageOverride,
                        patientCitizen
                );

        ResolvedBillingPrice resolvedPrice =
                setupBillingPricingService.resolveOrFallback(
                        pricingRequest
                );

        resolvedPrice = applyUomPriceFactor(item, resolvedPrice);

        validateResolvedPricing(item, resolvedPrice);

        return resolvedPrice;
    }

    /**
     * Attempts billing using the configured trigger first, then common
     * fallback events. Used when preparing default services so billing
     * still runs when the rule trigger is not ENCOUNTER_CREATED.
     */
    public BillingOperationResult processWithEventFallback(
            Long patientServiceProductId,
            Long encounterId,
            Long facilityId,
            String requestId
    ) {
        if (billingChargeService
                .findActiveChargeLine(
                        patientServiceProductId,
                        encounterId
                )
                .isPresent()) {
            return BillingOperationResult.skipped(
                    patientServiceProductId,
                    "Charge line already exists for this service."
            );
        }

        PatientServiceAndProduct item =
                findPatientServiceProduct(
                        patientServiceProductId
                );

        if (diagnosticChargeTimingService.isChargeDeferred(item)) {
            return BillingOperationResult.skipped(
                    patientServiceProductId,
                    "Billing rule defers this charge until its workflow trigger."
            );
        }

        BillingRuleResolveResponse billingRule =
                resolveBillingRule(item);

        List<BillingEventType> eventCandidates =
                buildChargeLineEventCandidates(item, billingRule);

        String baseRequestId =
                requestId == null
                        ? "PREPARE:"
                                + patientServiceProductId
                        : requestId.trim();

        BillingOperationResult lastResult = null;

        for (BillingEventType eventType : eventCandidates) {
            if (billingChargeService
                    .findActiveChargeLine(
                            patientServiceProductId,
                            encounterId
                    )
                    .isPresent()) {
                return BillingOperationResult.skipped(
                        patientServiceProductId,
                        "Charge line already exists for this service."
                );
            }

            LOG.info(
                    "[PREPARE_FALLBACK] Attempting billing "
                            + "pspId={} encounterId={} eventType={}",
                    patientServiceProductId,
                    encounterId,
                    eventType
            );

            BillingOperationResult result =
                    process(
                            patientServiceProductId,
                            eventType,
                            facilityId,
                            baseRequestId
                                    + ":"
                                    + eventType.name()
                    );

            lastResult = result;

            if (result.processed()
                    && result.chargeLineId() != null) {
                LOG.info(
                        "[PREPARE_FALLBACK] Billing succeeded "
                                + "pspId={} eventType={} chargeLineId={}",
                        patientServiceProductId,
                        eventType,
                        result.chargeLineId()
                );

                return result;
            }

            /*
             * The rule matched but the line is held for pre-approval, so no charge
             * line exists yet. Trying the remaining events would replace this result
             * with a trigger mismatch and hide the pre-approval hold.
             */
            if (result.processed()
                    && isHeldForPreAuthorization(patientServiceProductId)) {
                LOG.info(
                        "[PREPARE_FALLBACK] Billing deferred for pre-authorization "
                                + "pspId={} eventType={}",
                        patientServiceProductId,
                        eventType
                );

                return result;
            }
        }

        if (lastResult != null) {
            return lastResult;
        }

        return BillingOperationResult.skipped(
                patientServiceProductId,
                "No billing event matched the configured rule."
        );
    }

    /**
     * Called when treatment starts.
     */
    public BillingOperationResult onTreatmentStarted(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.TREATMENT_STARTED,
                facilityId,
                requestId
        );
    }

    /**
     * Called when a clinical item is ordered.
     */
    public BillingOperationResult onItemOrdered(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.ITEM_ORDERED,
                facilityId,
                requestId
        );
    }

    /**
     * Creates the charge line with the catalog or default billing rule.
     * Price calculation stays on the existing billing path. The rule only
     * chooses which billing event runs.
     */
    public BillingOperationResult onSelectedBillingRule(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        PatientServiceAndProduct item =
                findPatientServiceProduct(patientServiceProductId);

        BillingRuleResolveResponse billingRule =
                resolveBillingRule(item);

        return process(
                patientServiceProductId,
                resolveEventType(billingRule.billingTrigger()),
                facilityId,
                requestId
        );
    }

    /**
     * Called when medication is dispensed.
     */
    public BillingOperationResult onItemDispensed(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.ITEM_DISPENSED,
                facilityId,
                requestId
        );
    }

    /**
     * Called when service execution is completed.
     */
    public BillingOperationResult onServiceCompleted(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.SERVICE_COMPLETED,
                facilityId,
                requestId
        );
    }

    /**
     * Manual billing operation.
     */
    public BillingOperationResult onManualBilling(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        return process(
                patientServiceProductId,
                BillingEventType.MANUAL,
                facilityId,
                requestId
        );
    }

    /**
     * Creates a charge line when payment collection is attempted before billing
     * was prepared. Tries the configured billing trigger first, then common
     * fallback events (medications often bill on ORDERED/DISPENSED, not
     * ENCOUNTER_CREATED).
     */
    @Transactional(rollbackFor = Exception.class)
    public void ensureChargeLineCreated(
            Long patientServiceProductId,
            Long encounterId,
            Long facilityId,
            String requestId
    ) {
        if (billingChargeService
                .findActiveChargeLine(
                        patientServiceProductId,
                        encounterId
                )
                .isPresent()) {
            return;
        }

        PatientServiceAndProduct item =
                findPatientServiceProduct(
                        patientServiceProductId
                );

        if (diagnosticChargeTimingService.isChargeDeferred(item)) {
            throw new BadRequestAlertException(
                    "This charge line is created when the billing rule trigger is reached.",
                    ENTITY_NAME,
                    "billingRule.chargeDeferred"
            );
        }

        BillingRuleResolveResponse billingRule =
                resolveBillingRule(
                        item
                );

        List<BillingEventType> eventCandidates =
                buildChargeLineEventCandidates(
                        item,
                        billingRule
                );

        String baseRequestId =
                requestId == null
                        ? "ENSURE_CHARGE:"
                        + patientServiceProductId
                        : requestId.trim();

        for (BillingEventType eventType : eventCandidates) {
            if (billingChargeService
                    .findActiveChargeLine(
                            patientServiceProductId,
                            encounterId
                    )
                    .isPresent()) {
                return;
            }

            LOG.info(
                    "[ENSURE_CHARGE] Attempting billing "
                            + "pspId={} encounterId={} eventType={}",
                    patientServiceProductId,
                    encounterId,
                    eventType
            );

            BillingOperationResult result =
                    process(
                            patientServiceProductId,
                            eventType,
                            facilityId,
                            baseRequestId
                                    + ":"
                                    + eventType.name(),
                            true
                    );

            if (result.chargeLineId() != null
                    || billingChargeService
                    .findActiveChargeLine(
                            patientServiceProductId,
                            encounterId
                    )
                    .isPresent()) {
                LOG.info(
                        "[ENSURE_CHARGE] Charge line created "
                                + "pspId={} eventType={} chargeLineId={}",
                        patientServiceProductId,
                        eventType,
                        result.chargeLineId()
                );

                return;
            }
        }

        throw new BadRequestAlertException(
                "Unable to create a billing charge line for patient service/product "
                        + patientServiceProductId
                        + ". Bill the item from Prepare Services first.",
                ENTITY_NAME,
                "chargeLine.create.failed"
        );
    }

    private List<BillingEventType> buildChargeLineEventCandidates(
            PatientServiceAndProduct item,
            BillingRuleResolveResponse billingRule
    ) {
        Set<BillingEventType> candidates =
                new LinkedHashSet<>();

        if (billingRule != null
                && DiagnosticChargeTimingService.isWorkflowTrigger(
                        billingRule.billingTrigger()
                )) {
            if (diagnosticChargeTimingService.paymentApplies(item, billingRule)
                    && diagnosticChargeTimingService.triggerReached(
                            item,
                            billingRule.billingTrigger()
                    )) {
                candidates.add(
                        resolveEventType(billingRule.billingTrigger())
                );
            } else if (!diagnosticChargeTimingService.paymentApplies(
                    item,
                    billingRule
            )) {
                candidates.add(BillingEventType.ITEM_ORDERED);
            }

            return new ArrayList<>(candidates);
        }

        if (billingRule != null
                && billingRule.billingTrigger() != null) {
            candidates.add(
                    resolveEventType(
                            billingRule.billingTrigger()
                    )
            );
        }

        candidates.add(BillingEventType.DEBIT_NOTE);
        candidates.add(BillingEventType.ITEM_ORDERED);
        candidates.add(BillingEventType.ITEM_DISPENSED);
        candidates.add(BillingEventType.ENCOUNTER_CREATED);
        candidates.add(BillingEventType.TREATMENT_STARTED);
        candidates.add(BillingEventType.SERVICE_COMPLETED);
        candidates.add(BillingEventType.MANUAL);

        return new ArrayList<>(candidates);
    }

    private BillingEventType resolveEventType(
            BillingTrigger trigger
    ) {
        return switch (trigger) {
            case ENCOUNTER_CREATED ->
                    BillingEventType.ENCOUNTER_CREATED;

            case TREATMENT_STARTED ->
                    BillingEventType.TREATMENT_STARTED;

            case ORDERED ->
                    BillingEventType.ITEM_ORDERED;

            case DISPENSED ->
                    BillingEventType.ITEM_DISPENSED;

            case SERVICE_COMPLETED ->
                    BillingEventType.SERVICE_COMPLETED;

            case CHECKOUT ->
                    BillingEventType.CHECKOUT;

            case MANUAL ->
                    BillingEventType.MANUAL;

            case DEBIT_NOTE ->
                    BillingEventType.DEBIT_NOTE;

            case SUBMIT_ORDER ->
                    BillingEventType.SUBMIT_ORDER;

            case COLLECT_SAMPLE ->
                    BillingEventType.COLLECT_SAMPLE;

            case ACCEPT_ORDER ->
                    BillingEventType.ACCEPT_ORDER;

            case APPROVED ->
                    BillingEventType.APPROVED;
        };
    }

    /*
     * ============================================================
     * REPRICING
     * ============================================================
     */

    /**
     * Repricing after changing:
     *
     * - quantity
     * - insurance
     * - patient share
     * - service information
     * - pricing-effective date
     */
    public BillingOperationResult reprice(
            Long patientServiceProductId,
            Long facilityId,
            String requestId
    ) {
        validateInput(
                patientServiceProductId,
                BillingEventType.ITEM_UPDATED,
                facilityId,
                requestId
        );

        PatientServiceAndProduct item =
                findPatientServiceProduct(
                        patientServiceProductId
                );

        validatePatientItem(
                item
        );

        BillingRuleResolveResponse billingRule =
                resolveBillingRule(
                        item
                );

        validateBillingRule(
                item,
                billingRule
        );

        Long sourceId =
                resolveSourceId(
                        item
                );

        Long payerId =
                resolvePayerId(
                        item
                );

        BillingPricingResolveRequest pricingRequest =
                buildPricingRequest(
                        item,
                        facilityId,
                        sourceId,
                        payerId,
                        null,
                        null
                );

        ResolvedBillingPrice resolvedPrice =
                setupBillingPricingService
                        .resolveOrFallback(
                                pricingRequest
                        );

        resolvedPrice = applyUomPriceFactor(item, resolvedPrice);

        validateResolvedPricing(
                item,
                resolvedPrice
        );

        BillingPricingInput pricingInput =
                billingPricingInputFactory.create(
                        item,
                        resolvedPrice
                );

        BillingOperationResult result =
                billingTransactionService
                        .repricePatientItemBilling(
                                item.getId(),
                                billingRule,
                                pricingInput,
                                requestId.trim()
                        );

        LOG.info(
                "[REPRICE] Billing repricing completed "
                        + "pspId={} chargeId={} "
                        + "chargeLineId={} netAmount={} "
                        + "priceSource={}",
                result.patientServiceProductId(),
                result.chargeId(),
                result.chargeLineId(),
                result.netAmount(),
                resolvedPrice.priceSource()
        );

        submitPreAuthorizationAfterBilling(item.getEncounterId(), result);
        lockVisitTypeAfterUse(resolvedPrice, result);

        return result;
    }

    private void lockVisitTypeAfterUse(
            ResolvedBillingPrice resolvedPrice,
            BillingOperationResult result
    ) {
        if (result == null
                || !result.processed()
                || resolvedPrice == null
                || resolvedPrice.priceListItemId() == null) {
            return;
        }

        try {
            priceListSetupClient.lockVisitType(resolvedPrice.priceListItemId());
        } catch (RuntimeException exception) {
            LOG.warn(
                    "Unable to lock price-list visit type for itemId={}",
                    resolvedPrice.priceListItemId(),
                    exception
            );
        }
    }

    private void submitPreAuthorizationAfterBilling(
            Long encounterId,
            BillingOperationResult result
    ) {
        if (encounterId == null || result == null || !result.processed()) {
            return;
        }

        if (heldForWaseel(result.patientServiceProductId())) {
            /*
             * Same as a line Waseel flags when it is ordered: the pre-authorization is sent now,
             * so missing supporting info stops the order and opens the supporting info dialog.
             */
            encounterPreAuthorizationSyncService.submitPendingPreAuthorizationOrThrow(encounterId);
            return;
        }

        encounterPreAuthorizationSyncService.scheduleSyncAfterCommit(encounterId);
    }

    /**
     * Billing held the line for a Waseel pre-authorization (no local request): an eligibility
     * contract limit, or a coverage contract rule on a contract that is not NPHIES.
     * NPHIES holds already have their local request.
     */
    private boolean heldForWaseel(Long patientServiceProductId) {
        if (patientServiceProductId == null) {
            return false;
        }
        return patientServiceAndProductRepository.findById(patientServiceProductId)
                .filter(line -> line.getPreAuthorizationStatus() == PreAuthorizationStatus.PENDING_APPROVAL)
                .filter(line -> line.getPaymentStatus() == PaymentStatus.SKIPPED_PENDING_PRE_AUTH)
                .filter(line -> line.getPreAuthorizationRequestId() == null)
                .isPresent();
    }

    /*
     * ============================================================
     * CHECKOUT
     * ============================================================
     */

    @Transactional(rollbackFor = Exception.class)
    public BillingCheckoutResult checkout(
            BillingCheckoutRequest request
    ) {
        if (request == null) {
            throw new BadRequestAlertException(
                    "Billing checkout request is required.",
                    ENTITY_NAME,
                    "checkoutRequest.required"
            );
        }

        LOG.info(
                "[CHECKOUT] Billing checkout requested "
                        + "chargeId={} requestId={} checkoutBy={}",
                request.chargeId(),
                request.requestId(),
                request.checkoutBy()
        );

        BillingCheckoutResult result =
                billingTransactionService.checkout(
                        request
                );

        LOG.info(
                "[CHECKOUT] Billing checkout completed "
                        + "chargeId={} status={} "
                        + "patientOutstanding={} "
                        + "totalOutstanding={} "
                        + "financiallyClosed={}",
                result.chargeId(),
                result.chargeStatus(),
                result.patientOutstandingAmount(),
                result.totalOutstandingAmount(),
                result.financiallyClosed()
        );

        return result;
    }

    /*
     * ============================================================
     * SERVICE CANCELLATION
     * ============================================================
     */

    /**
     * Cancels one patient service/product financially.
     *
     * The transaction service coordinates:
     *
     * - wallet allocation reversal
     * - debit allocation reversal
     * - reservation release
     * - responsibility cancellation
     * - snapshot cancellation
     * - charge-line cancellation
     * - charge-header recalculation
     */
    @Transactional(rollbackFor = Exception.class)
    public BillingCancellationResult cancelPatientService(
            BillingCancellationRequest request
    ) {
        if (request == null) {
            throw new BadRequestAlertException(
                    "Billing cancellation request is required.",
                    ENTITY_NAME,
                    "cancellationRequest.required"
            );
        }

        LOG.info(
                "[CANCEL_SERVICE] Billing cancellation requested "
                        + "pspId={} cancellationReason={} "
                        + "requestId={}",
                request.patientServiceProductId(),
                request.cancellationReason(),
                request.requestId()
        );

        BillingCancellationResult result =
                billingTransactionService
                        .cancelPatientService(
                                request
                        );

        LOG.info(
                "[CANCEL_SERVICE] Billing cancellation completed "
                        + "pspId={} chargeId={} "
                        + "chargeLineId={} "
                        + "walletReversed={} "
                        + "debitReversed={} "
                        + "reservationReleased={} "
                        + "cancelled={}",
                result.patientServiceProductId(),
                result.chargeId(),
                result.chargeLineId(),
                result.walletAllocationReversedAmount(),
                result.debitAllocationReversedAmount(),
                result.releasedReservationAmount(),
                result.cancelled()
        );

        return result;
    }

    /*
     * ============================================================
     * REFUND
     * ============================================================
     */

    @Transactional(rollbackFor = Exception.class)
    public BillingRefundResult refund(
            BillingRefundRequest request
    ) {
        if (request == null) {
            throw new BadRequestAlertException(
                    "Billing refund request is required.",
                    ENTITY_NAME,
                    "refundRequest.required"
            );
        }

        LOG.info(
                "[REFUND] Billing refund requested "
                        + "patientId={} originalPaymentId={} "
                        + "amount={} source={} requestId={}",
                request.patientId(),
                request.originalPaymentId(),
                request.requestedAmount(),
                request.refundSourceType(),
                request.requestId()
        );

        BillingRefundResult result =
                billingTransactionService.refund(
                        request
                );

        LOG.info(
                "[REFUND] Billing refund completed "
                        + "refundId={} refundNumber={} "
                        + "amount={} status={} "
                        + "walletAvailable={}",
                result.refundId(),
                result.refundNumber(),
                result.refundedAmount(),
                result.status(),
                result.walletAvailableBalance()
        );

        if (result.refundId() != null) {
            patientActivityService.recordOccurred(
                    request.patientId(),
                    request.encounterId(),
                    null,
                    PatientActivityType.REFUND_OR_BILLING_INQUIRY,
                    PatientActivityService.SOURCE_BILLING_REFUND,
                    result.refundId(),
                    "Refund issued"
            );
        }

        return result;
    }

    /*
     * ============================================================
     * REFUND REVERSAL
     * ============================================================
     */

    @Transactional(rollbackFor = Exception.class)
    public BillingRefundReversalResult reverseRefund(
            BillingRefundReversalRequest request
    ) {
        if (request == null) {
            throw new BadRequestAlertException(
                    "Billing refund reversal request is required.",
                    ENTITY_NAME,
                    "refundReversalRequest.required"
            );
        }

        LOG.info(
                "[REVERSE_REFUND] Refund reversal requested "
                        + "refundId={} amount={} requestId={}",
                request.refundId(),
                request.amount(),
                request.requestId()
        );

        BillingRefundReversalResult result =
                billingTransactionService.reverseRefund(
                        request
                );

        LOG.info(
                "[REVERSE_REFUND] Refund reversal completed "
                        + "originalRefundId={} reversalRefundId={} "
                        + "amount={} originalStatus={} "
                        + "walletAvailable={}",
                result.originalRefundId(),
                result.reversalRefundId(),
                result.reversedAmount(),
                result.originalRefundStatus(),
                result.walletAvailableBalance()
        );

        return result;
    }

    /*
     * ============================================================
     * ENCOUNTER CANCELLATION
     * ============================================================
     */

    /**
     * Temporary encounter-level entry point.
     *
     * BillingTransactionService must internally cancel each patient
     * service/product through BillingCancellationService.
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancelEncounter(
            Long encounterId,
            String reason,
            String requestId
    ) {
        validateEncounterCancellationInput(
                encounterId,
                reason,
                requestId
        );

        LOG.info(
                "[CANCEL_ENCOUNTER] Encounter billing cancellation "
                        + "requested encounterId={} requestId={}",
                encounterId,
                requestId
        );

        billingTransactionService
                .cancelEncounterBilling(
                        encounterId,
                        reason.trim(),
                        requestId.trim()
                );

        LOG.info(
                "[CANCEL_ENCOUNTER] Encounter billing cancellation "
                        + "completed encounterId={} requestId={}",
                encounterId,
                requestId
        );
    }

    /*
     * ============================================================
     * PRICING REQUEST
     * ============================================================
     */

    private BillingPricingResolveRequest buildPricingRequest(
            PatientServiceAndProduct item,
            Long facilityId,
            Long sourceId,
            Long payerId,
            BillingCoverageType coverageOverride,
            Boolean patientCitizen
    ) {
        BillingCoverageType coverage = coverageOverride != null
                ? coverageOverride
                : resolveCoverageType(item);

        Long patientInsuranceId = coverage == BillingCoverageType.INSURANCE
                ? resolvePatientInsuranceId(item)
                : null;

        Long effectivePayerId = coverage == BillingCoverageType.INSURANCE
                ? payerId
                : null;

        return new BillingPricingResolveRequest(
                facilityId,
                item.getPatientId(),
                item.getEncounterId(),
                item.getBillingItemType(),
                sourceId,
                patientInsuranceId,
                effectivePayerId,
                coverage,
                item.getCurrency(),
                resolveTaxApplicableOn(
                        item
                ),
                resolveDiscountApplicableOn(
                        item
                ),
                LocalDate.now(),
                resolveEncounterType(item),
                patientCitizen != null
                        ? patientCitizen
                        : findIsCitizen(item.getPatientId())
        );
    }

    private Boolean findIsCitizen(Long patientId) {
        if (patientId == null) {
            return null;
        }

        return patientRepository.findById(patientId)
                .map(Patient::getIsCitizen)
                .orElse(null);
    }

    private EncounterType resolveEncounterType(PatientServiceAndProduct item) {
        if (item == null || item.getEncounterId() == null) {
            return null;
        }

        return patientEncounterRepository
                .findById(item.getEncounterId())
                .map(PatientEncounter::getEncounterType)
                .orElse(null);
    }

    private Long resolvePatientInsuranceId(
            PatientServiceAndProduct item
    ) {
        if (item.getPatientInsuranceId() != null) {
            return item.getPatientInsuranceId();
        }

        if (item.getEncounterId() == null) {
            return null;
        }

        return patientEncounterRepository
                .findById(item.getEncounterId())
                .map(PatientEncounter::getPatientInsuranceId)
                .orElse(null);
    }

    private BillingCoverageType resolveCoverageType(
            PatientServiceAndProduct item
    ) {
        if (item != null && item.isUncoveredCashItem()) {
            return BillingCoverageType.SELF_PAY;
        }

        BillingCoverageType coverage;
        if (item.getPatientInsuranceId() != null) {
            coverage = BillingCoverageType.INSURANCE;
        } else if (item.getEncounterId() == null) {
            coverage = BillingCoverageType.SELF_PAY;
        } else {
            coverage = encounterCoverageService
                    .getEncounterCoverage(item.getEncounterId())
                    .coverageType();
        }

        if (coverage == BillingCoverageType.INSURANCE
                && !isInsuranceCoverageInForce(item)) {
            LOG.info(
                    "[PRICING] Eligibility is not in-force. "
                            + "Using self-pay price list then setup. pspId={} encounterId={}",
                    item.getId(),
                    item.getEncounterId()
            );
            return BillingCoverageType.SELF_PAY;
        }

        return coverage;
    }

    private boolean isInsuranceCoverageInForce(
            PatientServiceAndProduct item
    ) {
        Long patientInsuranceId = resolvePatientInsuranceId(item);
        if (patientInsuranceId == null) {
            return false;
        }

        return patientInsuranceRepository
                .findById(patientInsuranceId)
                .map(insurancePatientShareCalculator::isLatestCoverageInForce)
                .orElse(false);
    }

    /*
     * ============================================================
     * ENTITY LOADERS
     * ============================================================
     */

    private boolean isHeldForPreAuthorization(
            Long patientServiceProductId
    ) {
        return findPatientServiceProduct(
                patientServiceProductId
        ).getPaymentStatus() == PaymentStatus.SKIPPED_PENDING_PRE_AUTH;
    }

    private PatientServiceAndProduct findPatientServiceProduct(
            Long id
    ) {
        return patientServiceAndProductRepository
                .findById(id)
                .orElseThrow(() ->
                        new NotFoundAlertException(
                                "Patient service/product not found with id "
                                        + id,
                                ENTITY_NAME,
                                "patientServiceProduct.notfound"
                        )
                );
    }

    /*
     * ============================================================
     * VALIDATION
     * ============================================================
     */

    private void validatePatientItem(
            PatientServiceAndProduct item
    ) {
        if (item.getPatientId() == null) {
            throw new BadRequestAlertException(
                    "Patient ID is missing from patient service/product.",
                    ENTITY_NAME,
                    "patientId.required"
            );
        }

        if (item.getEncounterId() == null) {
            throw new BadRequestAlertException(
                    "Encounter ID is missing from patient service/product.",
                    ENTITY_NAME,
                    "encounterId.required"
            );
        }

        if (item.getBillingItemType() == null) {
            throw new BadRequestAlertException(
                    "Billing item type is missing.",
                    ENTITY_NAME,
                    "billingItemType.required"
            );
        }

        if (item.getCurrency() == null) {
            throw new BadRequestAlertException(
                    "Currency is missing.",
                    ENTITY_NAME,
                    "currency.required"
            );
        }

        if (item.getQuantity() == null
                || item.getQuantity() <= 0) {
            throw new BadRequestAlertException(
                    "Quantity must be greater than zero. "
                            + "Use billing cancellation for quantity zero.",
                    ENTITY_NAME,
                    "quantity.invalid"
            );
        }
    }

    private void validateBillingRule(
            PatientServiceAndProduct item,
            BillingRuleResolveResponse rule
    ) {
        if (rule == null) {
            throw new BadRequestAlertException(
                    "Setup Service returned no billing rule.",
                    ENTITY_NAME,
                    "billingRule.notfound"
            );
        }

        if (rule.billingRuleId() == null) {
            throw new BadRequestAlertException(
                    "Resolved billing-rule ID is missing.",
                    ENTITY_NAME,
                    "billingRuleId.missing"
            );
        }

        if (rule.billingTrigger() == null) {
            throw new BadRequestAlertException(
                    "Resolved billing trigger is missing.",
                    ENTITY_NAME,
                    "billingTrigger.missing"
            );
        }

        if (rule.billingItemType() != null
                && rule.billingItemType()
                != item.getBillingItemType()) {

            throw new BadRequestAlertException(
                    "Billing rule item type does not match patient item type.",
                    ENTITY_NAME,
                    "billingRule.itemType.mismatch"
            );
        }
    }

    /**
     * Prices resolve per price base UOM unit. A line charged in another unit
     * (e.g. a UCC administration charged per BOX) keeps its factor, so every
     * pricing and re-pricing of the line is in the charged unit.
     */
    private ResolvedBillingPrice applyUomPriceFactor(
            PatientServiceAndProduct item,
            ResolvedBillingPrice resolvedPrice
    ) {
        BigDecimal factor = item.getUomPriceFactor();

        if (resolvedPrice == null
                || factor == null
                || factor.compareTo(BigDecimal.ONE) == 0) {
            return resolvedPrice;
        }

        return new ResolvedBillingPrice(
                scaleUnitPrice(resolvedPrice.unitPrice(), factor),
                resolvedPrice.currency(),
                resolvedPrice.priceSource(),
                resolvedPrice.setupSourceId(),
                resolvedPrice.priceListId(),
                resolvedPrice.priceListItemId(),
                resolvedPrice.pricingResponse(),
                scaleUnitPrice(resolvedPrice.setupUnitPrice(), factor),
                resolvedPrice.setupItemCode(),
                resolvedPrice.setupItemName()
        );
    }

    private BigDecimal scaleUnitPrice(BigDecimal unitPrice, BigDecimal factor) {
        return unitPrice == null
                ? null
                : unitPrice.multiply(factor).setScale(4, RoundingMode.HALF_UP);
    }

    private void validateResolvedPricing(
            PatientServiceAndProduct item,
            ResolvedBillingPrice resolvedPrice
    ) {
        if (resolvedPrice == null) {
            throw new BadRequestAlertException(
                    "No billing price could be resolved.",
                    ENTITY_NAME,
                    "pricing.notfound"
            );
        }

        if (resolvedPrice.priceSource() == null) {
            throw new BadRequestAlertException(
                    "Resolved billing price source is missing.",
                    ENTITY_NAME,
                    "priceSource.missing"
            );
        }

        if (resolvedPrice.unitPrice() == null
                || resolvedPrice.unitPrice().signum() < 0) {
            throw new BadRequestAlertException(
                    "Resolved unit price is invalid.",
                    ENTITY_NAME,
                    "unitPrice.invalid"
            );
        }

        if (resolvedPrice.currency() == null) {
            throw new BadRequestAlertException(
                    "Resolved pricing currency is missing.",
                    ENTITY_NAME,
                    "pricingCurrency.missing"
            );
        }

        if (resolvedPrice.currency()
                != item.getCurrency()) {
            throw new BadRequestAlertException(
                    "Resolved pricing currency does not match item currency.",
                    ENTITY_NAME,
                    "pricingCurrency.mismatch"
            );
        }

        if (resolvedPrice.resolvedFromPriceList()) {
            if (resolvedPrice.priceListId() == null) {
                throw new BadRequestAlertException(
                        "Resolved price-list ID is missing.",
                        ENTITY_NAME,
                        "priceListId.missing"
                );
            }

            if (resolvedPrice.priceListItemId() == null) {
                throw new BadRequestAlertException(
                        "Resolved price-list item ID is missing.",
                        ENTITY_NAME,
                        "priceListItemId.missing"
                );
            }

            if (resolvedPrice.pricingResponse() == null) {
                throw new BadRequestAlertException(
                        "Price-list response metadata is missing.",
                        ENTITY_NAME,
                        "pricingResponse.missing"
                );
            }
        }

        if (resolvedPrice.resolvedFromSetupFallback()
                && resolvedPrice.setupSourceId() == null) {

            throw new BadRequestAlertException(
                    "Setup source ID is required for fallback pricing.",
                    ENTITY_NAME,
                    "setupSourceId.missing"
            );
        }
    }

    private void validateInput(
            Long patientServiceProductId,
            BillingEventType eventType,
            Long facilityId,
            String requestId
    ) {
        if (patientServiceProductId == null) {
            throw new BadRequestAlertException(
                    "Patient service/product ID is required.",
                    ENTITY_NAME,
                    "patientServiceProductId.required"
            );
        }

        if (eventType == null) {
            throw new BadRequestAlertException(
                    "Billing event type is required.",
                    ENTITY_NAME,
                    "eventType.required"
            );
        }

        if (facilityId == null) {
            throw new BadRequestAlertException(
                    "Facility ID is required.",
                    ENTITY_NAME,
                    "facilityId.required"
            );
        }

        if (requestId == null
                || requestId.isBlank()) {
            throw new BadRequestAlertException(
                    "Request ID is required.",
                    ENTITY_NAME,
                    "requestId.required"
            );
        }
    }

    private void validateEncounterCancellationInput(
            Long encounterId,
            String reason,
            String requestId
    ) {
        if (encounterId == null) {
            throw new BadRequestAlertException(
                    "Encounter ID is required.",
                    ENTITY_NAME,
                    "encounterId.required"
            );
        }

        if (reason == null
                || reason.isBlank()) {
            throw new BadRequestAlertException(
                    "Encounter cancellation reason is required.",
                    ENTITY_NAME,
                    "reason.required"
            );
        }

        if (requestId == null
                || requestId.isBlank()) {
            throw new BadRequestAlertException(
                    "Request ID is required.",
                    ENTITY_NAME,
                    "requestId.required"
            );
        }
    }

    /*
     * ============================================================
     * SOURCE AND PAYER RESOLUTION
     * ============================================================
     */

    private Long resolvePayerId(
            PatientServiceAndProduct item
    ) {
        Long patientInsuranceId = resolvePatientInsuranceId(item);

        if (patientInsuranceId == null) {
            return null;
        }

        return patientInsuranceRepository
                .findById(patientInsuranceId)
                .map(insurance ->
                        nphiesPayerHelper.resolvePriceListPayerId(
                                insurance.getPayorId(),
                                insurance.getPayerNphiesId()
                        )
                )
                .filter(payerId -> payerId != null && payerId > 0)
                .orElse(null);
    }

    private BillingRuleResolveResponse resolveBillingRule(
            PatientServiceAndProduct item
    ) {
        Long catalogBillingRuleId =
                catalogBillingRuleLookupService.lookupBillingRuleId(
                        item
                );

        return setupBillingRuleService.resolve(
                item,
                catalogBillingRuleId
        );
    }

    private Long resolveSourceId(
            PatientServiceAndProduct item
    ) {
        return switch (item.getBillingItemType()) {

            case SERVICE ->
                    requireSourceId(
                            item.getServiceId(),
                            "service"
                    );

            case PROCEDURE ->
                    requireSourceId(
                            item.getProcedureId(),
                            "procedure"
                    );

            case MEDICATION ->
                    requireSourceId(
                            item.getBrandMedicationId(),
                            "brand medication"
                    );

            case LABORATORY,
                 RADIOLOGY,
                 PATHOLOGY ->
                    requireSourceId(
                            item.getDiagnosticTestId(),
                            "diagnostic test"
                    );

            case VACCINE ->
                    requireSourceId(
                            item.getVaccineBrandId(),
                            "vaccine brand"
                    );
        };
    }

    private Long requireSourceId(
            Long sourceId,
            String sourceName
    ) {
        if (sourceId == null) {
            throw new BadRequestAlertException(
                    "Missing " + sourceName + " ID.",
                    ENTITY_NAME,
                    "sourceId.required"
            );
        }

        return sourceId;
    }

    /*
     * ============================================================
     * TAX AND DISCOUNT APPLICABILITY
     *
     * Charge-line pricing resolves the tax for the item category.
     * A Charge Line tax applies when no category tax matches.
     * Invoice tax is applied later to the whole invoice.
     * ============================================================
     */

    private TaxApplicableOn resolveTaxApplicableOn(
            PatientServiceAndProduct item
    ) {
        return switch (item.getBillingItemType()) {
            case SERVICE -> TaxApplicableOn.SERVICE;
            case PROCEDURE -> TaxApplicableOn.PROCEDURE;
            case MEDICATION -> TaxApplicableOn.MEDICATION;
            case LABORATORY -> TaxApplicableOn.LABORATORY;
            case RADIOLOGY -> TaxApplicableOn.RADIOLOGY;
            case PATHOLOGY -> TaxApplicableOn.PATHOLOGY;
            // A vaccine is a medicinal product: it is taxed like a medication
            case VACCINE -> TaxApplicableOn.MEDICATION;
        };
    }

    private DiscountApplicableOn resolveDiscountApplicableOn(
            PatientServiceAndProduct item
    ) {
        return switch (item.getBillingItemType()) {

            case SERVICE,
                 PROCEDURE,
                 LABORATORY,
                 RADIOLOGY,
                 PATHOLOGY ->
                    DiscountApplicableOn.SERVICE;

            case MEDICATION,
                 VACCINE ->
                    DiscountApplicableOn.PRODUCT;
        };
    }
}