package com.dazzle.asklepios.integration.zatca.domain.enumeration;

import java.util.Locale;

/** Where a document sent to ZATCA stands. */
public enum ZatcaSubmissionStatus {
    /** Accepted by the EAPI and waiting to be passed to ZATCA. */
    QUEUED,
    /** Passed to ZATCA by the EAPI. */
    PROCESSED,
    /** Cleared by ZATCA (standard tax invoices). */
    CLEARED,
    /** Reported to ZATCA (simplified invoices). */
    REPORTED,
    /** Rejected by ZATCA. */
    REJECTED,
    /** Not sent: the EAPI could not be reached or refused the invoice. */
    FAILED;

    /** Statuses that keep the document with ZATCA, so it is not sent again. */
    public boolean isActive() {
        return this != REJECTED && this != FAILED;
    }

    /** Reads the EAPI status text (Queued, Processed, CLEARD, REPORTED, Rejected). Null when unknown. */
    public static ZatcaSubmissionStatus fromZatca(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "QUEUED" -> QUEUED;
            case "PROCESSED" -> PROCESSED;
            case "CLEARD", "CLEARED" -> CLEARED;
            case "REPORTED" -> REPORTED;
            case "REJECTED" -> REJECTED;
            default -> null;
        };
    }
}
