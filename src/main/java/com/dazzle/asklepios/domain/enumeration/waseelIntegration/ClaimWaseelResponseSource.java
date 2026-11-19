package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

/** Where a logged Waseel response came from. */
public enum ClaimWaseelResponseSource {
    /** Claim search run from the claims registry for all matching open claims. */
    REGISTRY_SEARCH,
    /** Upload summary and claim search run when one claim is refreshed. */
    CLAIM_REFRESH
}
