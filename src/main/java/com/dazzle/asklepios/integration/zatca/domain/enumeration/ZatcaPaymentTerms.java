package com.dazzle.asklepios.integration.zatca.domain.enumeration;

/** Payment terms of an EAPI invoice, with the code the EAPI expects. */
public enum ZatcaPaymentTerms {
    CASH("10", "Cash"),
    CREDIT("30", "Credit"),
    BANK_TRANSFER("43", "Bank Transfer"),
    CARD_PAYMENT("48", "Card Payment");

    private final String code;
    private final String label;

    ZatcaPaymentTerms(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }
}
