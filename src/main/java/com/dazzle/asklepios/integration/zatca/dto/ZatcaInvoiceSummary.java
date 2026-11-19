package com.dazzle.asklepios.integration.zatca.dto;

import java.math.BigDecimal;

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
        String vatExemptionReason
) {}
