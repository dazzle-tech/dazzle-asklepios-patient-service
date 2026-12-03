package com.dazzle.asklepios.integration.zatca.service;

import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.integration.waseel.service.ClaimAccountPermission;
import com.dazzle.asklepios.integration.zatca.client.ZatcaClient;
import com.dazzle.asklepios.integration.zatca.config.ZatcaProperties;
import com.dazzle.asklepios.integration.zatca.domain.ZatcaSubmission;
import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaSubmissionStatus;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaClaimInvoiceResponse;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceRequest;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceResponse;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceSummary;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaSubmissionResponse;
import com.dazzle.asklepios.integration.zatca.repository.ZatcaSubmissionRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * Sends the tax invoice of a settled claim to ZATCA through the EAPI. Every attempt is kept in
 * zatca_submission with the invoice sent and the EAPI answer.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ZatcaClaimInvoiceService {

    private static final String ENTITY_NAME = "zatcaInvoice";

    private final ZatcaProperties properties;
    private final ZatcaClient zatcaClient;
    private final ZatcaTokenService zatcaTokenService;
    private final ZatcaClaimInvoiceBuilder invoiceBuilder;
    private final ZatcaSubmissionRepository zatcaSubmissionRepository;
    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimAccountPermission claimAccountPermission;
    private final ZatcaFacilityLicense zatcaFacilityLicense;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public ZatcaClaimInvoiceResponse preview(Long claimId) {
        ClaimRequest claim = loadClaim(claimId);
        ZatcaSubmission latest = zatcaSubmissionRepository.findFirstByClaimRequestIdOrderByIdDesc(claimId).orElse(null);
        ZatcaInvoiceRequest invoice = claim.getSettledAt() == null ? null : invoiceBuilder.build(claim);
        String blockedReason = blockedReason(claim, invoice, latest);
        if (blockedReason == null && !claimAccountPermission.currentUserCanSettle()) {
            blockedReason = ClaimAccountPermission.PERMISSION_DENIED;
        }
        return new ZatcaClaimInvoiceResponse(
                invoice,
                invoice == null ? null : summary(invoice),
                toResponse(latest),
                blockedReason == null,
                blockedReason,
                invoice == null ? List.of() : invoiceBuilder.lineTaxes(claim)
        );
    }

    private ZatcaInvoiceSummary summary(ZatcaInvoiceRequest invoice) {
        return new ZatcaInvoiceSummary(
                invoice.docNum(),
                invoice.docDate(),
                invoice.customerInfo().cardName(),
                invoice.customerInfo().federalTaxId(),
                invoice.docTotal().subtract(invoice.taxSum()),
                invoice.taxSum(),
                invoice.docTotal(),
                properties.invoice().paymentTerms().label(),
                invoice.reasonCode() == null
                        ? null
                        : invoice.reasonCode().taxReasonCode() + " - " + invoice.reasonCode().taxReason(),
                invoice.invoiceLine().stream()
                        .map(ZatcaInvoiceRequest.InvoiceLine::taxCategory)
                        .distinct()
                        .map(category -> new ZatcaInvoiceSummary.VatCategory(category.code(), category.label()))
                        .toList()
        );
    }

    /** Not read-only: the attempt is saved even when the EAPI fails, so the failure stays on record. */
    @Transactional
    public ZatcaSubmissionResponse send(Long claimId) {
        claimAccountPermission.requireCanSettle();

        ClaimRequest claim = claimRequestRepository.findWithLockById(claimId)
                .orElseThrow(() -> claimNotFound(claimId));
        ZatcaSubmission latest = zatcaSubmissionRepository.findFirstByClaimRequestIdOrderByIdDesc(claimId).orElse(null);
        ZatcaInvoiceRequest invoice = claim.getSettledAt() == null ? null : invoiceBuilder.build(claim);
        String blockedReason = blockedReason(claim, invoice, latest);
        if (blockedReason != null) {
            throw new BadRequestAlertException(blockedReason, ENTITY_NAME, "invoice.notSendable");
        }

        ZatcaSubmission submission = ZatcaSubmission.builder()
                .financialDocumentId(claim.getFinancialDocumentId())
                .claimRequestId(claim.getId())
                .eInvoiceType(invoice.eInvoiceType())
                .docNum(invoice.docNum())
                .requestJson(toJson(invoice))
                .build();
        try {
            applyResponse(submission, postInvoice(invoice));
        } catch (RestClientException | IllegalStateException ex) {
            log.warn("[ZATCA] Invoice not sent claimId={} docNum={}", claimId, invoice.docNum(), ex);
            submission.setStatus(ZatcaSubmissionStatus.FAILED);
            submission.setErrorMessage(ex.getMessage());
        }

        ZatcaSubmission saved = zatcaSubmissionRepository.save(submission);
        log.info("[ZATCA] claimId={} docNum={} status={} uuid={}",
                claimId, saved.getDocNum(), saved.getStatus(), saved.getUuid());
        return toResponse(saved);
    }

    private String blockedReason(ClaimRequest claim, ZatcaInvoiceRequest invoice, ZatcaSubmission latest) {
        if (!zatcaFacilityLicense.isLicensed(claim)) {
            return "The facility of this visit has no ZATCA license (Facility setup -> Configuration).";
        }
        if (claim.getSettledAt() == null) {
            return "Settle the claim account first. Only the settled invoice, at the approved prices, goes to ZATCA.";
        }
        if (latest != null && latest.getStatus().isActive()) {
            return "The invoice was already sent to ZATCA (" + latest.getStatus().name() + ").";
        }
        if (invoice.docNum() == null) {
            return "The claim invoice has no document number.";
        }
        if (invoice.invoiceLine().isEmpty()) {
            return "The payer approved no item, so there is nothing to invoice.";
        }
        if (invoice.customerInfo().federalTaxId() == null) {
            return "The insurance company has no VAT number in the payer setup. ZATCA needs it on a tax invoice.";
        }
        if (!properties.enabled()) {
            return "ZATCA integration is not enabled.";
        }
        return null;
    }

    /** Logs in again once when the token expired. */
    private String postInvoice(ZatcaInvoiceRequest invoice) {
        try {
            return zatcaClient.postInvoice(zatcaTokenService.getToken(), invoice);
        } catch (HttpClientErrorException.Unauthorized ex) {
            zatcaTokenService.clearToken();
            return zatcaClient.postInvoice(zatcaTokenService.getToken(), invoice);
        }
    }

    private void applyResponse(ZatcaSubmission submission, String body) {
        submission.setResponseJson(body);
        ZatcaInvoiceResponse response = readResponse(body);
        submission.setUuid(response.uuid());
        submission.setIcv(response.icv());
        submission.setInvoiceHash(response.invoiceHash());
        submission.setSignedStatus(response.signedStatus());
        submission.setQrCode(response.qrCode());

        ZatcaSubmissionStatus status = ZatcaSubmissionStatus.fromZatca(response.zatcaStatus());
        boolean refused = Boolean.FALSE.equals(response.sdkValid()) || status == null;
        submission.setStatus(refused ? ZatcaSubmissionStatus.FAILED : status);
        submission.setErrorMessage(response.apiError() == null || response.apiError().isBlank()
                ? null
                : response.apiError());
    }

    private ZatcaInvoiceResponse readResponse(String body) {
        try {
            return objectMapper.readValue(body, ZatcaInvoiceResponse.class);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw new IllegalStateException("The EAPI answer could not be read: " + body, ex);
        }
    }

    private String toJson(ZatcaInvoiceRequest invoice) {
        try {
            return objectMapper.writeValueAsString(invoice);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize the ZATCA invoice", ex);
        }
    }

    private ClaimRequest loadClaim(Long claimId) {
        return claimRequestRepository.findById(claimId).orElseThrow(() -> claimNotFound(claimId));
    }

    private NotFoundAlertException claimNotFound(Long claimId) {
        return new NotFoundAlertException("Claim not found with id " + claimId, ENTITY_NAME, "claim.notfound");
    }

    private ZatcaSubmissionResponse toResponse(ZatcaSubmission submission) {
        if (submission == null) {
            return null;
        }
        return new ZatcaSubmissionResponse(
                submission.getId(),
                submission.getDocNum(),
                submission.getStatus(),
                submission.getUuid(),
                submission.getIcv(),
                submission.getInvoiceHash(),
                submission.getSignedStatus(),
                submission.getQrCode(),
                submission.getErrorMessage(),
                submission.getCreatedDate(),
                submission.getCreatedBy()
        );
    }
}
