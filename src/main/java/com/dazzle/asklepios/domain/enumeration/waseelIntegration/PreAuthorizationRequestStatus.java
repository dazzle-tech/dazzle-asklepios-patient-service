package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

/**
 * Status of a pre-authorization request as the user sees it, read from what Waseel returned
 * (submit outcome, search status/outcome, cancel status) or from the local decision (NPHIES contract).
 */
public enum PreAuthorizationRequestStatus {

    /** Sent to Waseel and waiting to be processed (submit outcome "Queued"). */
    QUEUED("Sent to Waseel and waiting to be processed."),

    /** With the payer and under adjudication (status/outcome "Pended"), or waiting for the local decision. */
    PENDED("Pre-authorization is with the payer and under adjudication."),

    /** Approved by the payer. */
    APPROVED("Approved by the payer."),

    /** Partly approved: the payer pays the approved amount, the patient the rest. */
    PARTIAL("Partly approved: the payer pays the approved amount and the patient the rest."),

    /** Rejected by the payer. */
    REJECTED("Rejected by the payer."),

    /** Stopped by a validation error (Waseel/NPHIES) or not sent: correct the data and resubmit. */
    ERROR("Stopped by a validation error or not sent. Correct the data and resubmit."),

    /** Cancelled at the payer. */
    CANCELLED("Cancelled.");

    private final String description;

    PreAuthorizationRequestStatus(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}
