package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.integration.waseel.event.EligibilityCheckSucceededEvent;
import com.dazzle.asklepios.integration.waseel.event.PreAuthorizationDecisionCommittedEvent;
import com.dazzle.asklepios.service.BillingInsuranceShareRedistributionService;
import com.dazzle.asklepios.service.BillingResponsibilityService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
public class EncounterInsuranceResponsibilityRefreshService {

    private static final Logger LOG =
            LoggerFactory.getLogger(
                    EncounterInsuranceResponsibilityRefreshService.class
            );

    private static final String SYSTEM_USER = "system";

    private final BillingResponsibilityService billingResponsibilityService;
    private final BillingInsuranceShareRedistributionService billingInsuranceShareRedistributionService;
    private final EncounterInsuranceResponsibilityRefreshService self;

    public EncounterInsuranceResponsibilityRefreshService(
            BillingResponsibilityService billingResponsibilityService,
            BillingInsuranceShareRedistributionService billingInsuranceShareRedistributionService,
            @Lazy EncounterInsuranceResponsibilityRefreshService self
    ) {
        this.billingResponsibilityService = billingResponsibilityService;
        this.billingInsuranceShareRedistributionService = billingInsuranceShareRedistributionService;
        this.self = self;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEligibilityCheckSucceeded(EligibilityCheckSucceededEvent event) {
        if (event == null || event.encounterId() == null) {
            return;
        }

        LOG.info(
                "[ELIGIBILITY_REFRESH] Refreshing encounter billing responsibilities "
                        + "encounterId={}",
                event.encounterId()
        );

        self.refreshEncounter(event.encounterId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPreAuthorizationDecisionCommitted(PreAuthorizationDecisionCommittedEvent event) {
        if (event == null || event.encounterId() == null) {
            return;
        }

        int refreshedLines = self.refreshEncounterAfterDecision(event.encounterId());

        LOG.info(
                "[PREAUTH_REFRESH] Refreshed billing responsibilities "
                        + "encounterId={} refreshedLines={}",
                event.encounterId(),
                refreshedLines
        );
    }

    /**
     * The normal refresh recalculates the lines without patient money; posted lines that the
     * patient already paid or reserved are then recalculated against the decision.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int refreshEncounterAfterDecision(Long encounterId) {
        int refreshed = billingResponsibilityService.refreshInsuranceResponsibilitiesForEncounter(encounterId);
        return refreshed + billingInsuranceShareRedistributionService.recalculatePaidLinesAfterDecision(
                encounterId,
                SYSTEM_USER
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int refreshEncounter(Long encounterId) {
        return billingResponsibilityService
                .refreshInsuranceResponsibilitiesForEncounter(encounterId);
    }
}
