package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;

import java.util.List;

/** The claim items to settle now, each with who carries the part the payer did not approve. */
public record ClaimAccountSettlementRequest(List<ItemSettlement> items) {

    /** @param responsibility required when the payer did not approve the whole item */
    public record ItemSettlement(Long claimItemId, ClaimShortfallResponsibility responsibility) {}
}
