package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

import java.math.BigDecimal;

/**
 * One claim item in the account settlement.
 *
 * @param claimedAmount  what the insurance still owed for the item before settlement
 * @param shortfallAmount the part the payer did not approve
 * @param reason          the payer's reason, or a price adjustment note when the payer gave none
 * @param choiceRequired  the user must choose who carries the shortfall
 * @param responsibility  who carries the shortfall, once chosen
 */
public record ClaimShortfallLineResponse(
        Long claimItemId,
        Integer sequence,
        String itemCode,
        String itemDescription,
        WaseelClaimStatus waseelStatus,
        BigDecimal claimedAmount,
        BigDecimal approvedAmount,
        BigDecimal shortfallAmount,
        String reason,
        boolean choiceRequired,
        ClaimShortfallResponsibility responsibility
) {}
