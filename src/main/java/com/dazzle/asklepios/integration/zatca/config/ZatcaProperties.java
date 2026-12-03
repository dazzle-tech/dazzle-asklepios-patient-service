package com.dazzle.asklepios.integration.zatca.config;

import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaPaymentTerms;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ZATCA e-invoicing through the EAPI installed on our own server (Abacus Cambridge external API),
 * which signs the invoice and passes it to the FATOORA portal.
 *
 * @param enabled      nothing is sent while false; the invoice can still be previewed
 * @param tokenMinutes how long a login token is reused before logging in again
 */
@ConfigurationProperties(prefix = "zatca")
public record ZatcaProperties(
        boolean enabled,
        String baseUrl,
        String email,
        String password,
        Integer timeoutSeconds,
        Integer tokenMinutes,
        Invoice invoice
) {

    /**
     * Fixed values of the claim tax invoice issued to the insurance company.
     *
     * @param eInvoiceType       EAPI invoice type: 1 = ARInvoicesStandard (tax invoice to a company)
     * @param docType            Item or Service
     * @param paymentTerms       CASH, CREDIT, BANK_TRANSFER or CARD_PAYMENT
     * @param zeroRateReasonCode ZATCA exemption reason sent when no line carries VAT
     */
    public record Invoice(
            int eInvoiceType,
            String docType,
            ZatcaPaymentTerms paymentTerms,
            String zeroRateReasonCode,
            String zeroRateReason
    ) {}

    @Override
    public String toString() {
        return "ZatcaProperties{enabled=" + enabled + ", baseUrl='" + baseUrl + "', email='" + email
                + "', password='***', timeoutSeconds=" + timeoutSeconds + "}";
    }
}
