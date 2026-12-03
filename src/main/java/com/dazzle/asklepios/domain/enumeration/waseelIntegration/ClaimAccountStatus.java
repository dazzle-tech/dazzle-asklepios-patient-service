package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

/** Where a claim's account stands after the payer decision, up to ZATCA. */
public enum ClaimAccountStatus {
    /** The payer decided the claim; its account is waiting to be settled. */
    NEEDS_SETTLEMENT("Needs settlement"),
    /** Some items are settled, others are still open. */
    PARTIALLY_SETTLED("Partially settled"),
    /** Settled; the tax invoice can be sent to ZATCA. */
    READY_FOR_ZATCA("Settled - Ready for ZATCA"),
    /** Sent to ZATCA and waiting for its answer. */
    SENT_TO_ZATCA("Sent to ZATCA"),
    /** Cleared or reported by ZATCA. */
    ZATCA_ACCEPTED("Accepted by ZATCA"),
    /** Rejected by ZATCA or not sent; can be sent again. */
    ZATCA_FAILED("ZATCA failed");

    private final String label;

    ClaimAccountStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
