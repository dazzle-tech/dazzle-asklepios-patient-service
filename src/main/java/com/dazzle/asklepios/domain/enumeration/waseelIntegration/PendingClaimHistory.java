package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

/** Whether an invoice waiting for a statement was claimed before under the same claim type, and how that ended. */
public enum PendingClaimHistory {
    /** Never sent to Waseel under this claim type. */
    NEW("New"),
    /** The payer rejected the last claim; the invoice left its statement. */
    REJECTED("Rejected"),
    /** The last claim could not be sent to Waseel; the invoice left its statement. */
    FAILED("Failed to send"),
    /** The last claim was sent, then returned to the monthly batch to be sent again. */
    RETURNED_FOR_RESUBMIT("Returned for resubmit"),
    /** Sent before under this claim type and still waiting for the payer. */
    CLAIMED_BEFORE("Claimed before");

    private final String label;

    PendingClaimHistory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** How the latest claim of the invoice ended; NEW when there is none or it was never sent. */
    public static PendingClaimHistory of(ClaimStatus status, boolean sent) {
        if (status == ClaimStatus.REJECTED) {
            return REJECTED;
        }
        if (status == ClaimStatus.FAILED) {
            return FAILED;
        }
        if (!sent) {
            return NEW;
        }
        return status == ClaimStatus.DRAFT ? RETURNED_FOR_RESUBMIT : CLAIMED_BEFORE;
    }
}
