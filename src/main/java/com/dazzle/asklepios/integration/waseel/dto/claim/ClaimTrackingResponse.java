package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimAccountStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaSubmissionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ClaimTrackingResponse(
        Long id,
        Long patientId,
        Long encounterId,
        Long financialDocumentId,
        Long preAuthorizationId,
        Long patientInsuranceId,
        WaseelClaimType claimType,
        WaseelClaimSubType claimSubType,
        String uploadName,
        Long uploadId,
        String provClaimNo,
        String claimReference,
        String settlementNo,
        String preAuthRefNo,
        Long approvalResponseId,
        BigDecimal totalNet,
        BigDecimal approvedAmount,
        WaseelClaimStatus waseelStatus,
        /** The Waseel status as Waseel writes it. */
        String waseelStatusLabel,
        /** Why the claim was rejected or found invalid, as Waseel's disposition says; null otherwise. */
        String insuranceStatusReason,
        ClaimStatus status,
        String outcome,
        String message,
        Instant submittedAt,
        Instant createdDate,
        String createdBy,
        Instant lastModifiedDate,
        String lastModifiedBy,
        boolean canResubmit,
        boolean canRefreshUpload,
        boolean canReturnForResubmit,
        /** Null while the payer has not decided the claim. */
        ClaimAccountStatus accountStatus,
        String accountStatusLabel,
        /** The settlement popup opens for claims that need settlement or are settled. */
        boolean canOpenSettlement,
        /** The claim's facility holds a ZATCA license; the ZATCA actions are shown only then. */
        boolean zatcaLicensed,
        boolean canViewZatcaInvoice,
        /** Settled, not held by ZATCA, and the current user may settle claim accounts. */
        boolean canSendToZatca,
        Instant settledAt,
        String settledBy,
        BigDecimal settledPatientDebt,
        BigDecimal settledHospitalWriteOff,
        ZatcaSubmissionStatus zatcaStatus,
        List<ClaimTrackingItemResponse> items,
        List<ClaimValidationError> validationErrors,
        String statusDescription
) {}
