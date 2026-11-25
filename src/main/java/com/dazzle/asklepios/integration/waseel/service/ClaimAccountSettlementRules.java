package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimAccountStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaSubmissionStatus;

/**
 * When a claim's account can be settled, judged from the claim alone.
 * Amount checks that need the invoice lines are done by {@link ClaimAccountSettlementService}.
 */
public final class ClaimAccountSettlementRules {

    private ClaimAccountSettlementRules() {
    }

    public static boolean canSettle(ClaimRequest claim) {
        return blockedReason(claim) == null;
    }

    /**
     * @param zatcaStatus   status of the claim's latest ZATCA submission, or null when never sent
     * @param itemsSettled  whether some of the claim's items are settled already
     * @return null while the claim cannot be settled yet (no final payer decision)
     */
    public static ClaimAccountStatus accountStatus(
            ClaimRequest claim,
            ZatcaSubmissionStatus zatcaStatus,
            boolean itemsSettled
    ) {
        if (claim.getSettledAt() == null) {
            if (!canSettle(claim)) {
                return null;
            }
            return itemsSettled ? ClaimAccountStatus.PARTIALLY_SETTLED : ClaimAccountStatus.NEEDS_SETTLEMENT;
        }
        if (zatcaStatus == null) {
            return ClaimAccountStatus.READY_FOR_ZATCA;
        }
        return switch (zatcaStatus) {
            case QUEUED, PROCESSED -> ClaimAccountStatus.SENT_TO_ZATCA;
            case CLEARED, REPORTED -> ClaimAccountStatus.ZATCA_ACCEPTED;
            case REJECTED, FAILED -> ClaimAccountStatus.ZATCA_FAILED;
        };
    }

    /** A settled claim can be sent to ZATCA until ZATCA holds it. */
    public static boolean canSendToZatca(ClaimAccountStatus accountStatus) {
        return accountStatus == ClaimAccountStatus.READY_FOR_ZATCA || accountStatus == ClaimAccountStatus.ZATCA_FAILED;
    }

    /** Null when the claim has a final payer decision and was not settled yet. */
    public static String blockedReason(ClaimRequest claim) {
        if (claim.getSettledAt() != null) {
            return "The account of this claim is already settled.";
        }
        WaseelClaimStatus waseelStatus = claim.getWaseelStatus();
        if (waseelStatus == null) {
            return "Waseel has not returned a payer decision for this claim yet.";
        }
        switch (waseelStatus) {
            case ACCEPTED -> {
                return "The payer received this claim but has not adjudicated it yet (no approved amount).";
            }
            case PENDED, QUEUED -> {
                return "The payer has not decided this claim yet (" + waseelStatus.name() + ").";
            }
            case CANCELLED -> {
                return "The claim was cancelled at Waseel.";
            }
            case ERROR, UNKNOWN -> {
                return "Waseel returned an unclear status. Refresh the claim first.";
            }
            default -> {
                // APPROVED, PARTIALLY_APPROVED and REJECTED are final decisions.
            }
        }
        if (claim.getStatus() != waseelStatus.claimStatus()) {
            return "The claim status does not match the Waseel decision. Refresh the claim first.";
        }
        if (waseelStatus != WaseelClaimStatus.REJECTED && claim.getApprovedAmount() == null) {
            return "Waseel has not returned the approved amount yet.";
        }
        return null;
    }
}
