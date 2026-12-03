package com.dazzle.asklepios.integration.zatca.domain.enumeration;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * VAT category of an invoice line as ZATCA defines it. Sent to the EAPI by its one-letter code;
 * the label is what the user reads.
 */
public enum ZatcaVatCategory {
    /** VAT at the standard rate (15 %). */
    STANDARD("S", "Standard rate"),
    /** Taxable at 0 %, e.g. private healthcare to a citizen; needs an exemption reason. */
    ZERO_RATED("Z", "Zero rated"),
    EXEMPT("E", "Exempt"),
    OUT_OF_SCOPE("O", "Out of scope");

    private final String code;
    private final String label;

    ZatcaVatCategory(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @JsonValue
    public String code() {
        return code;
    }

    public String label() {
        return label;
    }
}
