package com.dazzle.asklepios.integration.zatca.dto;

import java.math.BigDecimal;
import java.util.List;

/** The invoice header as shown to the user, read from the EAPI body so both always match. */
public record ZatcaInvoiceSummary(
        String invoiceNumber,
        String invoiceDate,
        String customerName,
        String customerVatNumber,
        BigDecimal totalBeforeVat,
        BigDecimal vatTotal,
        BigDecimal totalWithVat,
        String paymentTerms,
        String vatExemptionReason,
        /** The VAT categories of the invoice lines, in line order, with the name the user reads. */
        List<VatCategory> vatCategories
) {

    public record VatCategory(String code, String label) {}
}
