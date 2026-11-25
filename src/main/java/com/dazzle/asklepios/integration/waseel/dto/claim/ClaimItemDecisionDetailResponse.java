package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimWaseelResponseSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Why one claim item settles the way it does: the claim invoice line, the payer's adjudication as Waseel
 * returned it, the amounts the settlement uses, and the steps between them in plain words.
 *
 * @param invoiceLine     null when the item is not linked to a claim invoice line
 * @param payerDecision   null until the payer adjudicates the item
 * @param claimedAmount   what the insurance owes for the item, as compared in the settlement
 * @param approvedVat     VAT added to the benefit at the invoice line's own rate
 * @param approvedAmount  benefit plus that VAT; null until the payer decides
 * @param explanation     how the amounts were reached, one step per line
 * @param waseelItemJson  the item exactly as Waseel returned it, formatted; null when no response is kept
 */
public record ClaimItemDecisionDetailResponse(
        Long claimItemId,
        Integer sequence,
        String itemCode,
        String itemDescription,
        WaseelClaimStatus waseelStatus,
        String waseelStatusLabel,
        InvoiceLine invoiceLine,
        PayerDecision payerDecision,
        BigDecimal claimedAmount,
        BigDecimal approvedVat,
        BigDecimal approvedAmount,
        BigDecimal shortfallAmount,
        List<String> explanation,
        Long responseLogId,
        ClaimWaseelResponseSource responseSource,
        Instant responseDate,
        String waseelItemJson
) {

    /** The insurance side of the claim invoice line. {@code vatRate} is a percentage. */
    public record InvoiceLine(
            BigDecimal insuranceShare,
            BigDecimal shareBeforeVat,
            BigDecimal vat,
            BigDecimal vatRate
    ) {}

    /** Waseel's {@code adjudications} of the item, field by field. Amounts are without VAT except {@code tax}. */
    public record PayerDecision(
            BigDecimal submitted,
            BigDecimal eligible,
            BigDecimal benefit,
            BigDecimal tax,
            BigDecimal copay,
            BigDecimal deductible,
            BigDecimal discount,
            BigDecimal rejected,
            BigDecimal patientShare,
            BigDecimal approvedQuantity,
            List<Reason> reasons
    ) {}

    public record Reason(String code, String description) {}
}
