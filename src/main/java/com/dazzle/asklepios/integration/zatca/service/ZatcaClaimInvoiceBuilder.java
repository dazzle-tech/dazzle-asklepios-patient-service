package com.dazzle.asklepios.integration.zatca.service;

import com.dazzle.asklepios.client.setup.TaxClient;
import com.dazzle.asklepios.client.setup.dto.TaxDTO;
import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.enumeration.billing.BillingPricingSnapshotStatus;
import com.dazzle.asklepios.integration.waseel.service.ClaimItemVat;
import com.dazzle.asklepios.integration.zatca.config.ZatcaProperties;
import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaVatCategory;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceLineTax;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceRequest;
import com.dazzle.asklepios.integration.zatca.repository.ZatcaSubmissionRepository;
import com.dazzle.asklepios.repository.BillingPricingSnapshotRepository;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.FinancialDocumentItemRepository;
import com.dazzle.asklepios.repository.FinancialDocumentRepository;
import com.dazzle.asklepios.service.InsurancePayerCompanyService;
import com.dazzle.asklepios.service.dto.InsurancePayerCompanyResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the tax invoice of a settled claim for ZATCA. The invoice is issued to the insurance company and
 * carries what the payer approved, item by item: the benefit from the Waseel decision and VAT at the claim
 * invoice line's own rate ({@link ClaimItemVat}), so zero-rated care stays zero-rated whatever tax the payer
 * computed. Dated on the settlement. Rejected items and unapproved amounts are not invoiced: they were settled
 * to the patient or written off.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ZatcaClaimInvoiceBuilder {

    private static final int MONEY_SCALE = 2;
    /** EAPI buyer identification code for a commercial registration number. */
    private static final String COMMERCIAL_REGISTRATION = "CRN";

    private final ZatcaProperties properties;
    private final ClaimItemRepository claimItemRepository;
    private final FinancialDocumentRepository financialDocumentRepository;
    private final FinancialDocumentItemRepository financialDocumentItemRepository;
    private final InsurancePayerCompanyService insurancePayerCompanyService;
    private final BillingPricingSnapshotRepository billingPricingSnapshotRepository;
    private final TaxClient taxClient;
    private final ZatcaSubmissionRepository zatcaSubmissionRepository;

    /**
     * The invoice number sent to ZATCA. An invoice claimed under more than one claim type is invoiced once per
     * claim: the invoice number stays with the first claim sent, and another claim type adds its code.
     */
    private String docNum(ClaimRequest claim) {
        String number = financialDocumentRepository.findById(claim.getFinancialDocumentId())
                .map(FinancialDocument::getDocumentNumber)
                .orElse(null);
        if (number == null || claim.getClaimType() == null) {
            return number;
        }
        boolean takenByAnotherClaim = zatcaSubmissionRepository.existsByFinancialDocumentIdAndDocNumAndClaimRequestIdNot(
                claim.getFinancialDocumentId(), number, claim.getId());
        return takenByAnotherClaim ? number + "-" + claim.getClaimType().waseelCode().toUpperCase(Locale.ROOT) : number;
    }

    /** @param claim a settled claim */
    public ZatcaInvoiceRequest build(ClaimRequest claim) {
        ZatcaProperties.Invoice settings = properties.invoice();
        Map<Long, FinancialDocumentItem> invoiceLines = claimInvoiceLines(claim);
        List<ZatcaInvoiceRequest.InvoiceLine> lines = invoicedItems(claim).stream()
                .map(item -> invoiceLine(item, invoiceLines.get(item.getFinancialDocumentItemId())))
                .toList();

        BigDecimal taxSum = total(lines, ZatcaInvoiceRequest.InvoiceLine::taxTotal);
        boolean noVat = lines.stream().allMatch(line -> line.taxCategory() == ZatcaVatCategory.ZERO_RATED);

        return new ZatcaInvoiceRequest(
                settings.eInvoiceType(),
                claim.getSettledAt().toString(),
                docNum(claim),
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

    /**
     * The tax setup that priced each invoiced item, in the order of the invoice lines: the tax of the latest
     * active pricing snapshot of the item's charge line, named from the tax setup.
     */
    public List<ZatcaInvoiceLineTax> lineTaxes(ClaimRequest claim) {
        Map<Long, FinancialDocumentItem> invoiceLines = claimInvoiceLines(claim);
        List<ClaimItem> items = invoicedItems(claim);
        List<Long> chargeLineIds = items.stream()
                .map(item -> invoiceLines.get(item.getFinancialDocumentItemId()))
                .filter(Objects::nonNull)
                .map(FinancialDocumentItem::getBillingChargeLineId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Long> taxIdByChargeLine = new HashMap<>();
        if (!chargeLineIds.isEmpty()) {
            billingPricingSnapshotRepository
                    .findAllByChargeLine_IdInAndStatusOrderByIdDesc(chargeLineIds, BillingPricingSnapshotStatus.ACTIVE)
                    .forEach(snapshot -> taxIdByChargeLine.putIfAbsent(snapshot.getChargeLine().getId(), snapshot.getTaxId()));
        }
        Map<Long, TaxDTO> taxes = new HashMap<>();
        return items.stream()
                .map(item -> {
                    FinancialDocumentItem invoiceLine = invoiceLines.get(item.getFinancialDocumentItemId());
                    Long taxId = invoiceLine == null ? null : taxIdByChargeLine.get(invoiceLine.getBillingChargeLineId());
                    TaxDTO tax = taxId == null ? null : taxes.computeIfAbsent(taxId, this::tax);
                    return new ZatcaInvoiceLineTax(
                            item.getItemCode(),
                            taxId,
                            tax == null ? null : tax.code(),
                            tax == null ? null : tax.name()
                    );
                })
                .toList();
    }

    /** The items the invoice carries: those the payer approved an amount for, in claim order. */
    private List<ClaimItem> invoicedItems(ClaimRequest claim) {
        return claimItemRepository.findByClaimRequestIdOrderBySequenceAsc(claim.getId())
                .stream()
                .filter(item -> money(item.getApprovedAmount()).signum() > 0)
                .toList();
    }

    private Map<Long, FinancialDocumentItem> claimInvoiceLines(ClaimRequest claim) {
        return financialDocumentItemRepository.findByDocument_Id(claim.getFinancialDocumentId())
                .stream()
                .collect(Collectors.toMap(FinancialDocumentItem::getId, Function.identity()));
    }

    /** Null when the tax setup cannot be read, so the invoice preview still opens. */
    private TaxDTO tax(Long taxId) {
        try {
            return taxClient.getTax(taxId);
        } catch (RuntimeException ex) {
            log.warn("[ZATCA] Tax setup not read taxId={}", taxId, ex);
            return null;
        }
    }

    private ZatcaInvoiceRequest.InvoiceLine invoiceLine(ClaimItem item, FinancialDocumentItem invoiceLine) {
        BigDecimal lineTotal = money(item.getApprovedAmount());
        BigDecimal tax = ClaimItemVat.on(lineTotal, invoiceLine);
        BigDecimal quantity = quantity(item, lineTotal);
        return new ZatcaInvoiceRequest.InvoiceLine(
                tax.signum() > 0 ? ZatcaVatCategory.STANDARD : ZatcaVatCategory.ZERO_RATED,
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
     * The insurance company the claim was sent to, as the buyer of the tax invoice: its VAT number and head office
     * address come from its NPHIES payer setup ({@link InsurancePayerCompanyService}). When the setup cannot be
     * read, the missing VAT number stops the invoice from being sent.
     */
    private ZatcaInvoiceRequest.CustomerInfo customerInfo(ClaimRequest claim) {
        InsurancePayerCompanyResponse company = insurancePayerCompanyService
                .forPatientInsurance(claim.getPatientInsuranceId(), claim.getEncounterId())
                .orElse(null);
        if (company == null) {
            return new ZatcaInvoiceRequest.CustomerInfo(null, null, null);
        }
        boolean hasVatNumber = company.vatNumber() != null;
        return new ZatcaInvoiceRequest.CustomerInfo(
                company.name(),
                company.vatNumber(),
                new ZatcaInvoiceRequest.AddressExtension(
                        null,
                        company.headOfficeAddress(),
                        null,
                        company.postalCode(),
                        company.cityName(),
                        null,
                        null,
                        !hasVatNumber && company.commercialRegistrationNo() != null
                                ? new ZatcaInvoiceRequest.CustomerIdentification(
                                        COMMERCIAL_REGISTRATION, company.commercialRegistrationNo())
                                : null
                )
        );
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
