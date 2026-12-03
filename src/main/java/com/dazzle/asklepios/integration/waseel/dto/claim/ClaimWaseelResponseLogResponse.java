package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimWaseelResponseSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record ClaimWaseelResponseLogResponse(
        Long id,
        ClaimWaseelResponseSource source,
        WaseelClaimStatus waseelStatus,
        String waseelStatusLabel,
        ClaimStatus claimStatus,
        BigDecimal approvedAmount,
        String responseJson,
        Instant createdDate,
        String createdBy
) {}
