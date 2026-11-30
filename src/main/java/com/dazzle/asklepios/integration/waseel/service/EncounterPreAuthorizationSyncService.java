package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.dazzle.asklepios.integration.waseel.event.EligibilityCheckSucceededEvent;
import com.dazzle.asklepios.integration.waseel.event.EncounterPreAuthorizationSyncEvent;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.CoverageApprovalRoutingService;
import com.dazzle.asklepios.service.CoverageApprovalRoutingService.ApprovalRoute;
import com.dazzle.asklepios.service.CoveragePreApprovalLimitService;
import com.dazzle.asklepios.service.eligibility.EligibilityContractApprovalService;
import com.dazzle.asklepios.service.event.EncounterDiagnosesChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.EnumSet;
import java.util.List;

@Service
public class EncounterPreAuthorizationSyncService {

    private static final Logger LOG =
            LoggerFactory.getLogger(EncounterPreAuthorizationSyncService.class);

    private static final EnumSet<PreAuthorizationStatus> FINAL_PRE_AUTHORIZATION_STATUSES =
            EnumSet.of(PreAuthorizationStatus.APPROVED, PreAuthorizationStatus.REJECTED);

    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final PreAuthorizationResolutionService preAuthorizationResolutionService;
    private final PreAuthorizationSubmissionService preAuthorizationSubmissionService;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final CoverageApprovalRoutingService coverageApprovalRoutingService;
    private final CoveragePreApprovalLimitService coveragePreApprovalLimitService;
    private final EligibilityContractApprovalService eligibilityContractApprovalService;
    private final EncounterPreAuthorizationSyncService self;

    public EncounterPreAuthorizationSyncService(
            PatientServiceAndProductRepository patientServiceAndProductRepository,
            EncounterInsuranceEligibilityService encounterInsuranceEligibilityService,
            PreAuthorizationResolutionService preAuthorizationResolutionService,
            PreAuthorizationSubmissionService preAuthorizationSubmissionService,
            ApplicationEventPublisher applicationEventPublisher,
            CoverageApprovalRoutingService coverageApprovalRoutingService,
            CoveragePreApprovalLimitService coveragePreApprovalLimitService,
            EligibilityContractApprovalService eligibilityContractApprovalService,
            @Lazy EncounterPreAuthorizationSyncService self
    ) {
        this.patientServiceAndProductRepository = patientServiceAndProductRepository;
        this.encounterInsuranceEligibilityService = encounterInsuranceEligibilityService;
        this.preAuthorizationResolutionService = preAuthorizationResolutionService;
        this.preAuthorizationSubmissionService = preAuthorizationSubmissionService;
        this.applicationEventPublisher = applicationEventPublisher;
        this.coverageApprovalRoutingService = coverageApprovalRoutingService;
        this.coveragePreApprovalLimitService = coveragePreApprovalLimitService;
        this.eligibilityContractApprovalService = eligibilityContractApprovalService;
        this.self = self;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void syncEncounter(Long encounterId) {
        doSyncEncounter(encounterId, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void syncEncounter(Long encounterId, BillingCoverageType coverageType) {
        doSyncEncounter(encounterId, coverageType);
    }

    /**
     * A diagnosis change can make the contract require pre-approval for any line of the visit,
     * posted lines included: they are flagged and sent, then the unposted lines are synced as usual.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void syncAfterDiagnosesChanged(Long encounterId) {
        int postedLinesForWaseel = coveragePreApprovalLimitService.flagPostedLinesForApproval(encounterId);
        doSyncEncounter(encounterId, null);
        if (postedLinesForWaseel > 0) {
            submitPendingPreAuthorization(encounterId);
        }
    }

    private void doSyncEncounter(Long encounterId, BillingCoverageType coverageType) {
        if (encounterId == null) {
            return;
        }

        if (!encounterInsuranceEligibilityService.shouldEvaluatePreAuthorization(
                encounterId,
                coverageType
        )) {
            LOG.info(
                    "[PREAUTH_SYNC] Skipping encounterId={} — visit is not insurance",
                    encounterId
            );
            return;
        }

        boolean insuranceVisitContext =
                coverageType == BillingCoverageType.INSURANCE
                        || encounterInsuranceEligibilityService.shouldEvaluatePreAuthorization(
                                encounterId
                        );

        ApprovalRoute approvalRoute = coverageApprovalRoutingService.encounterRoute(encounterId);
        boolean localApproval = approvalRoute == ApprovalRoute.LOCAL;

        List<PatientServiceAndProduct> items =
                patientServiceAndProductRepository.findByEncounterId(encounterId);

        if (items == null || items.isEmpty()) {
            LOG.debug("[PREAUTH_SYNC] No billing items found for encounterId={}", encounterId);
            return;
        }

        boolean hasPendingItems = false;

        for (PatientServiceAndProduct item : items) {
            if (Boolean.TRUE.equals(item.getIsBilled())) {
                continue;
            }

            if (item.isUncoveredCashItem()) {
                continue;
            }

            // NPHIES contract: a line that already has a local request keeps its hold.
            if (localApproval && item.getPreAuthorizationRequestId() != null) {
                continue;
            }

            if (item.getPreAuthorizationStatus() != null
                    && FINAL_PRE_AUTHORIZATION_STATUSES.contains(item.getPreAuthorizationStatus())) {
                continue;
            }

            PreAuthorizationResolutionService.Resolution resolution =
                    preAuthorizationResolutionService.resolve(
                            encounterId,
                            item.getBillingItemType(),
                            item.getProcedureId(),
                            item.getServiceId(),
                            item.getDiagnosticTestId(),
                            item.getBrandMedicationId(),
                            insuranceVisitContext,
                            item.getCurrency()
                    );

            preAuthorizationResolutionService.applyEncounterInsuranceLink(
                    item,
                    encounterId,
                    insuranceVisitContext
            );

            // The patient eligibility contract keeps a line held when it crosses a contract limit.
            if (!resolution.required() && !localApproval
                    && eligibilityContractApprovalService.requiresPreAuthorization(item, items)) {
                resolution = PreAuthorizationResolutionService.Resolution.pendingApproval();
            }

            // A line billing held for Waseel on a coverage contract limit (after the Waseel online contract) stays held.
            if (!resolution.required() && !localApproval
                    && item.getPreAuthorizationStatus() == PreAuthorizationStatus.PENDING_APPROVAL
                    && item.getPreAuthorizationRequestId() == null
                    && coveragePreApprovalLimitService.requiresWaseelApproval(item)) {
                resolution = PreAuthorizationResolutionService.Resolution.pendingApproval();
            }

            preAuthorizationResolutionService.apply(item, resolution);

            if (resolution.required()) {
                hasPendingItems = true;

                LOG.info(
                        "[PREAUTH_SYNC] Item requires pre-authorization. encounterId={}, itemId={}, billingItemType={}, brandMedicationId={}, serviceId={}, procedureId={}, diagnosticTestId={}",
                        encounterId,
                        item.getId(),
                        item.getBillingItemType(),
                        item.getBrandMedicationId(),
                        item.getServiceId(),
                        item.getProcedureId(),
                        item.getDiagnosticTestId()
                );
            }
        }

        patientServiceAndProductRepository.saveAll(items);
        patientServiceAndProductRepository.flush();

        if (!hasPendingItems) {
            LOG.debug("[PREAUTH_SYNC] No pending pre-authorization items for encounterId={}", encounterId);
            return;
        }

        if (localApproval) {
            openLocalRequests(encounterId);
            return;
        }

        submitPendingPreAuthorization(encounterId);
    }

    public void submitPendingPreAuthorization(Long encounterId) {
        if (encounterId == null) {
            return;
        }

        LOG.info(
                "[PREAUTH_SYNC] Backend auto-submit triggered for encounterId={}",
                encounterId
        );

        try {
            if (coverageApprovalRoutingService.encounterUsesLocalApproval(encounterId)) {
                openLocalRequests(encounterId);
                return;
            }
            if (!hasItemsWaitingForWaseel(encounterId)) {
                return;
            }
            preAuthorizationSubmissionService.submitIfRequired(encounterId);
        } catch (RuntimeException ex) {
            LOG.warn(
                    "[PREAUTH_SYNC] Pre-authorization submission failed for encounterId={}. Items remain pending. reason={}",
                    encounterId,
                    ex.getMessage(),
                    ex
            );
        }
    }

    /**
     * Submits pending pre-authorization synchronously within the caller transaction.
     * Propagates failures so the caller can roll back the ordered item.
     */
    public void submitPendingPreAuthorizationOrThrow(Long encounterId) {
        if (encounterId == null) {
            return;
        }

        LOG.info(
                "[PREAUTH_SYNC] Synchronous pre-authorization submit for encounterId={}",
                encounterId
        );

        if (coverageApprovalRoutingService.encounterUsesLocalApproval(encounterId)) {
            openLocalRequests(encounterId);
            return;
        }

        if (!hasItemsWaitingForWaseel(encounterId)) {
            LOG.info(
                    "[PREAUTH_SYNC] No items waiting for Waseel for encounterId={}. "
                            + "Local coverage pre-approval holds already have their own request.",
                    encounterId
            );
            return;
        }

        preAuthorizationSubmissionService.submitIfRequiredJoiningTransaction(encounterId);
    }

    /**
     * NPHIES contract: no Waseel submission and no eligibility check.
     * Pending lines get a local pre-approval request instead.
     */
    private void openLocalRequests(Long encounterId) {
        int opened = coveragePreApprovalLimitService.openLocalRequestsForEncounter(encounterId);
        LOG.info(
                "[PREAUTH_SYNC] NPHIES contract, Waseel skipped. encounterId={} localRequestsOpened={}",
                encounterId,
                opened
        );
    }

    /**
     * Items held by the coverage-contract pre-approval limit already carry a local
     * request id, so they are not sent to Waseel and need no eligibility check.
     * Only items still waiting for a Waseel request continue to submission.
     */
    private boolean hasItemsWaitingForWaseel(Long encounterId) {
        return patientServiceAndProductRepository
                .findByEncounterIdAndPreAuthorizationStatusAndPreAuthorizationRequestIdIsNull(
                        encounterId,
                        PreAuthorizationStatus.PENDING_APPROVAL
                )
                .stream()
                .anyMatch(PreAuthorizationSubmissionService::waitsForWaseel);
    }

    /**
     * Schedules sync/submit after commit so pending PSP rows are visible
     * to the REQUIRES_NEW pre-authorization submission transaction.
     */
    public void afterItemPersisted(Long encounterId) {
        scheduleSyncAfterCommit(encounterId);
    }

    public void scheduleSyncAfterCommit(Long encounterId) {
        scheduleSyncAfterCommit(encounterId, null);
    }

    public void scheduleSyncAfterCommit(
            Long encounterId,
            BillingCoverageType coverageType
    ) {
        if (encounterId == null) {
            return;
        }

        LOG.info(
                "[PREAUTH_SYNC] Scheduling backend sync after commit for encounterId={}",
                encounterId
        );

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            applicationEventPublisher.publishEvent(
                    new EncounterPreAuthorizationSyncEvent(encounterId, coverageType)
            );
            return;
        }

        self.syncEncounter(encounterId, coverageType);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEncounterPreAuthorizationSync(EncounterPreAuthorizationSyncEvent event) {
        if (event == null || event.encounterId() == null) {
            return;
        }

        LOG.info(
                "[PREAUTH_SYNC] Running post-commit sync for encounterId={}",
                event.encounterId()
        );

        self.syncEncounter(event.encounterId(), event.coverageType());
    }

    /**
     * Contract pre-approval can depend on the visit diagnoses, so a diagnosis change checks the
     * visit lines again. Only visits under a NPHIES or HYBRID contract; Waseel-only visits are unchanged.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEncounterDiagnosesChanged(EncounterDiagnosesChangedEvent event) {
        if (event == null || event.encounterId() == null) {
            return;
        }
        try {
            if (coverageApprovalRoutingService.encounterRoute(event.encounterId()) == ApprovalRoute.WASEEL) {
                return;
            }
            LOG.info(
                    "[PREAUTH_SYNC] Visit diagnoses changed, checking contract pre-approval. encounterId={}",
                    event.encounterId()
            );
            self.syncAfterDiagnosesChanged(event.encounterId());
        } catch (RuntimeException ex) {
            LOG.warn(
                    "[PREAUTH_SYNC] Pre-approval check after a diagnosis change failed. encounterId={} reason={}",
                    event.encounterId(),
                    ex.getMessage(),
                    ex
            );
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEligibilityCheckSucceeded(EligibilityCheckSucceededEvent event) {
        if (event == null || event.encounterId() == null) {
            return;
        }

        self.syncEncounter(event.encounterId());
    }
}
