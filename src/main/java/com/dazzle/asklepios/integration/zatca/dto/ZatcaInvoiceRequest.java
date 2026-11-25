package com.dazzle.asklepios.integration.zatca.dto;

import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaVatCategory;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/** Body of POST /api/Zatca, as described in the EAPI document. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ZatcaInvoiceRequest(
        @JsonProperty("eInvoiceType") int eInvoiceType,
        String docDate,
        String docNum,
        /** Document total with VAT. */
        BigDecimal docTotal,
        String docType,
        /** Total VAT. */
        BigDecimal taxSum,
        /** Invoice numbers a credit or debit note refers to. */
        String precedingDocNums,
        BigDecimal discountPercent,
        String paymentTerms,
        CustomerInfo customerInfo,
        List<InvoiceLine> invoiceLine,
        /** Mandatory when no line carries VAT. */
        ReasonCode reasonCode
) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CustomerInfo(
            String cardName,
            /** Customer VAT number, 15 digits. */
            @JsonProperty("federalTaxID") String federalTaxId,
            AddressExtension addressExtension
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AddressExtension(
            String billToStreetNo,
            String billToStreet,
            String billToCountry,
            String billToZipCode,
            String billToCity,
            String billToBuilding,
            String billToCounty,
            /** Mandatory only when the customer has no VAT number. */
            CustomerIdentification customerIdentification
    ) {}

    /** code: CRN, TIN, 700, SAG, MOM, MLS, NAT, GCC, IQA, PAS or OTH. */
    public record CustomerIdentification(String code, String value) {}

    /**
     * @param taxCategory sent as its code: S (standard), Z (zero rated), E (exempt) or O (out of scope)
     * @param lineTotal   after discount and before VAT
     * @param price       unit price before discount and before VAT
     */
    public record InvoiceLine(
            ZatcaVatCategory taxCategory,
            BigDecimal taxTotal,
            BigDecimal lineTotal,
            String itemDescription,
            String itemCode,
            BigDecimal quantity,
            BigDecimal price,
            BigDecimal discountPercent,
            BigDecimal taxPercentage
    ) {}

    public record ReasonCode(String taxReasonCode, String taxReason) {}
}
