package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

import java.util.Arrays;
import java.util.Locale;

/**
 * Payer decision on a claim (or claim item) as Waseel's claim search reports it. Each value keeps the exact text Waseel
 * sends, shown as is to the user, and the claim status it leads to; a null claim status means the claim stays as it
 * is (still waiting, or not a decision).
 * <p>
 * Texts seen from Waseel: pended, Accepted, partial, approved, rejected, Invalid. queued, cancelled and error are not
 * confirmed yet; a different spelling still maps through the known variants.
 */
public enum WaseelClaimStatus {
    /** Held by the payer for review. */
    PENDED("pended", null),
    /** Waiting in the payer's queue. */
    QUEUED("queued", null),
    /** Received and accepted for processing by the payer, not adjudicated yet: no benefit amount comes with it. */
    ACCEPTED("Accepted", null),
    APPROVED("approved", ClaimStatus.ACCEPTED),
    PARTIALLY_APPROVED("partial", ClaimStatus.ACCEPTED),
    REJECTED("rejected", ClaimStatus.REJECTED),
    CANCELLED("cancelled", null),
    ERROR("error", null),
    /** Waseel found the claim invalid and did not pass it to the payer for a decision. */
    INVALID("Invalid", null),
    /** A status Waseel sent that is not listed here; it is logged so it can be added. */
    UNKNOWN("Unknown", null);

    private final String label;
    private final ClaimStatus claimStatus;

    WaseelClaimStatus(String label, ClaimStatus claimStatus) {
        this.label = label;
        this.claimStatus = claimStatus;
    }

    /** The status as Waseel writes it. */
    public String label() {
        return label;
    }

    /** The claim status this decision leads to, or null when the claim stays as it is. */
    public ClaimStatus claimStatus() {
        return claimStatus;
    }

    /** Null-safe {@link #label()}. */
    public static String labelOf(WaseelClaimStatus status) {
        return status == null ? null : status.label();
    }

    /**
     * Reads Waseel's status text. Waseel's own wording is matched exactly first ("Accepted" is not "Approved");
     * known variants follow. A value not recognised is UNKNOWN. Returns null when Waseel sent no status.
     */
    public static WaseelClaimStatus fromWaseel(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = normalize(value);
        return Arrays.stream(values())
                .filter(status -> status != UNKNOWN && normalize(status.label).equals(normalized))
                .findFirst()
                .orElseGet(() -> fromVariant(normalized));
    }

    private static WaseelClaimStatus fromVariant(String normalized) {
        if (normalized.contains("partial")) {
            return PARTIALLY_APPROVED;
        }
        if (normalized.contains("reject") || normalized.contains("denied") || normalized.startsWith("not")) {
            return REJECTED;
        }
        if (normalized.contains("accept")) {
            return ACCEPTED;
        }
        if (normalized.contains("approve")) {
            return APPROVED;
        }
        if (normalized.contains("cancel")) {
            return CANCELLED;
        }
        if (normalized.contains("error") || normalized.contains("fail")) {
            return ERROR;
        }
        return switch (normalized) {
            case "pending" -> PENDED;
            default -> UNKNOWN;
        };
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }
}
