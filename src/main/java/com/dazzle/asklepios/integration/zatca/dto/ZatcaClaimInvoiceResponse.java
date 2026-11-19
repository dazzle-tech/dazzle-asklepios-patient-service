package com.dazzle.asklepios.integration.zatca.dto;

/**
 * The tax invoice of a settled claim as it would be sent to ZATCA, and whether it can be sent now.
 *
 * @param invoice          the exact EAPI body; null when the claim has no invoice to send yet
 * @param summary          the invoice header for display; null with the invoice
 * @param latestSubmission null when the claim was never sent
 * @param blockedReason    why it cannot be sent now, or null when it can
 */
public record ZatcaClaimInvoiceResponse(
        ZatcaInvoiceRequest invoice,
        ZatcaInvoiceSummary summary,
        ZatcaSubmissionResponse latestSubmission,
        boolean canSend,
        String blockedReason
) {}
