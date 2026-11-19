package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;

import java.util.List;

/** Who carries the shortfall of each claim item the payer did not fully approve. */
public record ClaimAccountSettlementRequest(List<ShortfallChoice> choices) {

    public record ShortfallChoice(Long claimItemId, ClaimShortfallResponsibility responsibility) {}
}
