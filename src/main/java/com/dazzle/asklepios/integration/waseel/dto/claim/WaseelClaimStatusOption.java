package com.dazzle.asklepios.integration.waseel.dto.claim;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;

/** One Waseel status for the registry filter: the value to send back and Waseel's text to show. */
public record WaseelClaimStatusOption(WaseelClaimStatus value, String label) {

    public static WaseelClaimStatusOption of(WaseelClaimStatus status) {
        return new WaseelClaimStatusOption(status, status.label());
    }
}
