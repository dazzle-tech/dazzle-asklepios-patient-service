package com.dazzle.asklepios.service.dto.billing;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimSettlementMembershipStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;

import java.math.BigDecimal;
import java.time.Instant;

public record ClaimSettlementInvoiceLineResponse(
        Long financialDocumentId,
        String invoiceNumber,
        Long patientId,
        String patientName,
        String medicalRecordNumber,
        String visitNumber,
        String visitType,
        Long claimId,
        ClaimStatus claimStatus,
        String claimReference,
        BigDecimal claimShare,
        BigDecimal patientShare,
        ClaimSettlementMembershipStatus membershipStatus,
        String releaseReason,
        Instant releasedAt,
        WaseelClaimType claimType
) {
}
