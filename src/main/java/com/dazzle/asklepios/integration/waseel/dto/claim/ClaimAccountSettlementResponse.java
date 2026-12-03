package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Account settlement of one claim after the payer decision.
 *
 * @param patientInsuranceBalance what the insurance still owes for all the patient's invoiced visits
 * @param visitInsuranceBalance   what the insurance still owes for this claim's items
 * @param shortfallAmount         the part of the visit balance the payer did not approve
 * @param patientDebtAmount       the shortfall moved to the patient (settled claims)
 * @param hospitalWriteOffAmount  the shortfall written off by the hospital (settled claims)
 * @param blockedReason           why the account cannot be settled now, or null when it can
 */
public record ClaimAccountSettlementResponse(
        Long claimId,
        WaseelClaimStatus waseelStatus,
        BigDecimal claimShare,
        BigDecimal patientInsuranceBalance,
        BigDecimal visitInsuranceBalance,
        BigDecimal approvedAmount,
        BigDecimal shortfallAmount,
        BigDecimal patientDebtAmount,
        BigDecimal hospitalWriteOffAmount,
        List<ClaimShortfallLineResponse> lines,
        Instant settledAt,
        String settledBy,
        Long settlementResponseLogId,
        boolean canSettle,
        String blockedReason
) {}
