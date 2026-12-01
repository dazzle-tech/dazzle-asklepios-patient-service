package com.dazzle.asklepios.domain.enumeration.billing;

public enum BillingCoverageType {

    SELF_PAY,

    INSURANCE,

    /**
     * Instant contract opened at registration from a referral / coverage letter:
     * a payer covers the visit by the letter's copayment, limit and service scope.
     */
    COVERAGE_LETTER;

    /** A payer carries part of the bill and the encounter is linked to a patient coverage account. */
    public boolean isPayerCovered() {
        return this == INSURANCE || this == COVERAGE_LETTER;
    }

    /**
     * The coverage the setup price lists understand: a coverage letter is priced from
     * the payer price list exactly like insurance.
     */
    public BillingCoverageType pricingCoverage() {
        return this == COVERAGE_LETTER ? INSURANCE : this;
    }

    public static boolean isPayerCovered(BillingCoverageType coverageType) {
        return coverageType != null && coverageType.isPayerCovered();
    }
}
