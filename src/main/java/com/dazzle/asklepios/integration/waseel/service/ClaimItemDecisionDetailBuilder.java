package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimWaseelResponseLog;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse.InvoiceLine;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse.PayerDecision;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse.Reason;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Explains one claim item of the account settlement: reads the item's adjudication from the Waseel response the
 * decision came from, and writes out how the invoice line, the payer's benefit and the line's VAT give the approved
 * and not approved amounts. The amounts themselves are the settlement's own; nothing is recalculated here.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClaimItemDecisionDetailBuilder {

    private static final int MONEY_SCALE = 2;

    private final ObjectMapper objectMapper;

    /**
     * @param claimed   what the insurance owes for the item, as the settlement compares it
     * @param approved  the settlement's approved amount (benefit plus the line's VAT); null while undecided
     * @param shortfall the settlement's not approved amount; null while undecided
     * @param response  the Waseel response the decision came from; null when none is kept
     */
    public ClaimItemDecisionDetailResponse build(
            ClaimItem item,
            FinancialDocumentItem invoiceItem,
            BigDecimal claimed,
            BigDecimal approved,
            BigDecimal shortfall,
            ClaimWaseelResponseLog response
    ) {
        JsonNode waseelItem = waseelItem(response, item.getSequence());
        InvoiceLine invoiceLine = invoiceLine(invoiceItem);
        PayerDecision payerDecision = payerDecision(waseelItem);
        BigDecimal approvedVat = item.getApprovedAmount() == null
                ? null
                : ClaimItemVat.on(item.getApprovedAmount(), invoiceItem);

        return new ClaimItemDecisionDetailResponse(
                item.getId(),
                item.getSequence(),
                item.getItemCode(),
                item.getItemDescription(),
                item.getWaseelStatus(),
                WaseelClaimStatus.labelOf(item.getWaseelStatus()),
                invoiceLine,
                payerDecision,
                claimed,
                approvedVat,
                approved,
                shortfall,
                explanation(item, invoiceLine, payerDecision, claimed, approvedVat, approved, shortfall),
                response == null ? null : response.getId(),
                response == null ? null : response.getSource(),
                response == null ? null : response.getCreatedDate(),
                pretty(waseelItem)
        );
    }

    private List<String> explanation(
            ClaimItem item,
            InvoiceLine invoiceLine,
            PayerDecision payer,
            BigDecimal claimed,
            BigDecimal approvedVat,
            BigDecimal approved,
            BigDecimal shortfall
    ) {
        List<String> steps = new ArrayList<>();
        if (invoiceLine == null) {
            steps.add("The item is not linked to a line of the claim invoice.");
        } else if (invoiceLine.vat().signum() > 0) {
            steps.add("Insurance share on the invoice line: " + amount(invoiceLine.insuranceShare())
                    + " (" + amount(invoiceLine.shareBeforeVat()) + " + VAT " + amount(invoiceLine.vat())
                    + " at " + invoiceLine.vatRate().toPlainString() + "%).");
        } else {
            steps.add("Insurance share on the invoice line: " + amount(invoiceLine.insuranceShare())
                    + ". The line carries no VAT.");
        }
        if (invoiceLine != null && claimed != null && claimed.compareTo(invoiceLine.insuranceShare()) != 0) {
            steps.add("Owed by the insurance for this item: " + amount(claimed) + ".");
        }

        if (approved == null) {
            steps.add("The payer has not adjudicated this item yet.");
            return steps;
        }
        BigDecimal benefit = money(item.getApprovedAmount());
        if (item.getWaseelStatus() == WaseelClaimStatus.REJECTED || benefit.signum() == 0) {
            steps.add("Rejected by the payer: nothing approved.");
        } else {
            steps.add("Approved by the payer (benefit, without VAT): " + amount(benefit)
                    + (payer != null && payer.submitted() != null ? " of " + amount(payer.submitted()) + " submitted" : "")
                    + ".");
            if (payer != null && payer.eligible() != null && payer.submitted() != null
                    && payer.eligible().compareTo(payer.submitted()) < 0) {
                steps.add("The payer considered " + amount(payer.eligible()) + " eligible.");
            }
            String deductions = deductions(payer);
            if (deductions != null) {
                steps.add("Payer deductions: " + deductions + ".");
            }
            steps.add(approvedVat != null && approvedVat.signum() > 0
                    ? "VAT on the approved amount at the line's rate (" + invoiceLine.vatRate().toPlainString()
                            + "%): " + amount(approvedVat) + "."
                    : "No VAT is added to the approved amount, as the invoice line carries none.");
            if (payer != null && payer.tax() != null && approvedVat != null
                    && payer.tax().compareTo(approvedVat) != 0) {
                steps.add("The payer's own tax (" + amount(payer.tax())
                        + ") is not used: VAT follows the invoice line.");
            }
        }

        steps.add("Approved with VAT: " + amount(approved) + ".");
        if (shortfall != null && shortfall.signum() > 0) {
            steps.add("Not approved: " + amount(claimed) + " - " + amount(approved) + " = " + amount(shortfall) + ".");
            steps.add(payer != null && !payer.reasons().isEmpty()
                    ? "Payer reason: see the reasons below."
                    : "The payer sent no reason for the difference.");
        } else {
            steps.add("Fully approved: nothing is left for the patient or the hospital.");
        }
        return steps;
    }

    private static String deductions(PayerDecision payer) {
        if (payer == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        addIfPositive(parts, "copay", payer.copay());
        addIfPositive(parts, "deductible", payer.deductible());
        addIfPositive(parts, "discount", payer.discount());
        addIfPositive(parts, "rejected", payer.rejected());
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private static void addIfPositive(List<String> parts, String label, BigDecimal value) {
        if (value != null && value.signum() > 0) {
            parts.add(label + " " + amount(value));
        }
    }

    private static InvoiceLine invoiceLine(FinancialDocumentItem invoiceItem) {
        if (invoiceItem == null) {
            return null;
        }
        BigDecimal share = money(invoiceItem.getInsuranceShareAmount());
        BigDecimal vat = ClaimItemVat.on(share, invoiceItem).signum() > 0 ? money(invoiceItem.getTaxAmount()) : money(null);
        return new InvoiceLine(share, share.subtract(vat), vat, ClaimItemVat.ratePercent(invoiceItem));
    }

    /** The item's {@code adjudications}; null until the payer adjudicates it. */
    private static PayerDecision payerDecision(JsonNode waseelItem) {
        JsonNode adjudications = waseelItem == null ? null : waseelItem.get("adjudications");
        if (adjudications == null || adjudications.isNull()) {
            return null;
        }
        List<Reason> reasons = new ArrayList<>();
        JsonNode reasonCodes = adjudications.get("adjudicationReasonCode");
        if (reasonCodes != null && reasonCodes.isArray()) {
            reasonCodes.forEach(reason -> reasons.add(new Reason(text(reason.get("code")), text(reason.get("description")))));
        }
        return new PayerDecision(
                decimal(adjudications.get("submitted")),
                decimal(adjudications.get("eligible")),
                decimal(adjudications.get("benefit")),
                decimal(adjudications.get("tax")),
                decimal(adjudications.get("copay")),
                decimal(adjudications.get("deductible")),
                decimal(adjudications.get("discount")),
                decimal(adjudications.get("rejected")),
                decimal(adjudications.get("patientShare")),
                decimal(adjudications.get("approvedQuantity")),
                reasons
        );
    }

    /** The item with the given sequence number in the response's {@code itemList}. */
    private JsonNode waseelItem(ClaimWaseelResponseLog response, Integer sequence) {
        if (response == null || response.getResponseJson() == null || sequence == null) {
            return null;
        }
        try {
            JsonNode itemList = objectMapper.readTree(response.getResponseJson()).get("itemList");
            if (itemList == null || !itemList.isArray()) {
                return null;
            }
            for (JsonNode waseelItem : itemList) {
                if (waseelItem.path("sequenceNo").asInt(-1) == sequence) {
                    return waseelItem;
                }
            }
        } catch (JsonProcessingException ex) {
            log.warn("[CLAIM_ITEM_DETAIL] Unreadable Waseel response logId={}", response.getId(), ex);
        }
        return null;
    }

    private String pretty(JsonNode node) {
        if (node == null) {
            return null;
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            return node.toString();
        }
    }

    private static BigDecimal decimal(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        try {
            return new BigDecimal(node.asText().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() || node.asText().isBlank() ? null : node.asText().trim();
    }

    private static String amount(BigDecimal value) {
        return money(value).toPlainString();
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
