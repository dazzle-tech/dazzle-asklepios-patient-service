package com.dazzle.asklepios.integration.zatca.service;

import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.integration.zatca.config.ZatcaProperties;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceRequest;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.FinancialDocumentRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Builds the tax invoice of a settled claim for ZATCA. The invoice is issued to the insurance company and
 * carries what the payer approved, item by item (benefit and its VAT from the Waseel decision), dated on
 * the settlement. Rejected items and unapproved amounts are not invoiced: they were settled to the
 * patient or written off.
 */
@Component
@RequiredArgsConstructor
public class ZatcaClaimInvoiceBuilder {

    private static final int MONEY_SCALE = 2;
    private static final String VAT_CATEGORY = "S";
    private static final String ZERO_RATE_CATEGORY = "Z";

    private final ZatcaProperties properties;
    private final ClaimItemRepository claimItemRepository;
    private final FinancialDocumentRepository financialDocumentRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;

    /** @param claim a settled claim */
    public ZatcaInvoiceRequest build(ClaimRequest claim) {
        ZatcaProperties.Invoice settings = properties.invoice();
        List<ZatcaInvoiceRequest.InvoiceLine> lines =
                claimItemRepository.findByClaimRequestIdOrderBySequenceAsc(claim.getId())
                        .stream()
                        .filter(item -> money(item.getApprovedAmount()).signum() > 0)
                        .map(this::invoiceLine)
                        .toList();

        BigDecimal taxSum = total(lines, ZatcaInvoiceRequest.InvoiceLine::taxTotal);
        boolean noVat = lines.stream().allMatch(line -> ZERO_RATE_CATEGORY.equals(line.taxCategory()));

        return new ZatcaInvoiceRequest(
                settings.eInvoiceType(),
                claim.getSettledAt().toString(),
                financialDocumentRepository.findById(claim.getFinancialDocumentId())
                        .map(FinancialDocument::getDocumentNumber)
                        .orElse(null),
                total(lines, ZatcaInvoiceRequest.InvoiceLine::lineTotal).add(taxSum),
                settings.docType(),
                taxSum,
                null,
                money(null),
                settings.paymentTerms().code(),
                customerInfo(claim),
                lines,
                noVat && !lines.isEmpty()
                        ? new ZatcaInvoiceRequest.ReasonCode(settings.zeroRateReasonCode(), settings.zeroRateReason())
                        : null
        );
    }

    private ZatcaInvoiceRequest.InvoiceLine invoiceLine(ClaimItem item) {
        BigDecimal lineTotal = money(item.getApprovedAmount());
        BigDecimal tax = money(item.getApprovedTax());
        BigDecimal quantity = quantity(item, lineTotal);
        return new ZatcaInvoiceRequest.InvoiceLine(
                tax.signum() > 0 ? VAT_CATEGORY : ZERO_RATE_CATEGORY,
                tax,
                lineTotal,
                item.getItemDescription(),
                item.getItemCode(),
                quantity,
                lineTotal.divide(quantity, MONEY_SCALE, RoundingMode.HALF_UP),
                money(null),
                tax.signum() > 0
                        ? tax.multiply(BigDecimal.valueOf(100)).divide(lineTotal, 0, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO
        );
    }

    /**
     * The claimed quantity when the approved amount splits evenly over it; otherwise one unit, so ZATCA's
     * price x quantity = line total check always holds.
     */
    private BigDecimal quantity(ClaimItem item, BigDecimal lineTotal) {
        BigDecimal quantity = item.getQuantity();
        if (quantity == null || quantity.signum() <= 0) {
            return BigDecimal.ONE;
        }
        BigDecimal price = lineTotal.divide(quantity, MONEY_SCALE, RoundingMode.HALF_UP);
        return price.multiply(quantity).compareTo(lineTotal) == 0 ? quantity.stripTrailingZeros() : BigDecimal.ONE;
    }

    /**
     * The insurance company the claim was sent to. Its VAT number and national address are not kept in the
     * payer setup yet, so only the name is filled.
     */
    private ZatcaInvoiceRequest.CustomerInfo customerInfo(ClaimRequest claim) {
        Long patientInsuranceId = claim.getPatientInsuranceId() != null
                ? claim.getPatientInsuranceId()
                : patientEncounterRepository.findById(claim.getEncounterId())
                        .map(PatientEncounter::getPatientInsuranceId)
                        .orElse(null);
        String payerName = patientInsuranceId == null
                ? null
                : patientInsuranceRepository.findById(patientInsuranceId)
                        .map(PatientInsurance::getPayerName)
                        .orElse(null);
        return new ZatcaInvoiceRequest.CustomerInfo(payerName, null, null);
    }

    private static BigDecimal total(
            List<ZatcaInvoiceRequest.InvoiceLine> lines,
            Function<ZatcaInvoiceRequest.InvoiceLine, BigDecimal> amount
    ) {
        return lines.stream().map(amount).filter(Objects::nonNull).reduce(money(null), BigDecimal::add);
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
