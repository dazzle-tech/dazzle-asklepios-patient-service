package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One claim item in the account settlement.
 *
 * @param claimedAmount  what the insurance still owed for the item before settlement
 * @param shortfallAmount the part the payer did not approve
 * @param reason          the payer's reasons exactly as Waseel returned them, one per line; null when none were sent
 * @param choiceRequired  the user must choose who carries the shortfall
 * @param responsibility  who carries the shortfall, once chosen
 * @param settleable      the item is open and can be settled now
 * @param blockedReason   why the open item cannot be settled now; null when it can or is settled
 * @param settledAt       when the item was settled; null while open
 */
public record ClaimShortfallLineResponse(
        Long claimItemId,
        Integer sequence,
        String itemCode,
        String itemDescription,
        WaseelClaimStatus waseelStatus,
        String waseelStatusLabel,
        BigDecimal claimedAmount,
        BigDecimal approvedAmount,
        BigDecimal shortfallAmount,
        String reason,
        boolean choiceRequired,
        ClaimShortfallResponsibility responsibility,
        boolean settleable,
        String blockedReason,
        Instant settledAt,
        String settledBy
) {}
