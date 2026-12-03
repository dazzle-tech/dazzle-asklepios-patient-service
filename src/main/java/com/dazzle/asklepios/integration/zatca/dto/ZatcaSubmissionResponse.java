package com.dazzle.asklepios.integration.zatca.dto;

import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaSubmissionStatus;

import java.time.Instant;

public record ZatcaSubmissionResponse(
        Long id,
        String docNum,
        ZatcaSubmissionStatus status,
        String uuid,
        String icv,
        String invoiceHash,
        String signedStatus,
        String qrCode,
        String errorMessage,
        Instant createdDate,
        String createdBy
) {}
