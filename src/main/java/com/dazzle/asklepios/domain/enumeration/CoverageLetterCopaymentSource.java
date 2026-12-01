package com.dazzle.asklepios.domain.enumeration;

/** Where the patient copayment of a coverage letter comes from. */
public enum CoverageLetterCopaymentSource {
    /** The percentage typed on the letter. */
    PERCENTAGE,
    /** The payer coverage contract copayment, when one matches. */
    CONTRACT
}
