package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationRequestStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.integration.waseel.dto.preAuthorization.response.PreAuthorizationSearchItem;
import com.dazzle.asklepios.integration.waseel.dto.preAuthorization.response.PreAuthorizationSearchResponse;

import java.util.Locale;

final class PreAuthorizationWaseelStatusMapper {

    private PreAuthorizationWaseelStatusMapper() {}

    static PreAuthorizationStatus mapHeaderStatus(PreAuthorizationSearchResponse response) {
        if (response == null) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        return mapStatusAndOutcome(response.status(), response.outcome());
    }

    /**
     * Outcome "error" is a validation failure of the message (for example NPHIES IB-xxxxx), not a
     * payer decision: the line stays held and the request is resubmitted, so the patient is not
     * asked to pay or cancel. Otherwise the status wins, because a rejected or partial response
     * also has the outcome "Processing Complete".
     */
    static PreAuthorizationStatus mapStatusAndOutcome(String status, String outcome) {
        if (isTechnicalError(status) || isTechnicalError(outcome)) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        return mapStatusText(firstNonBlank(status, outcome));
    }

    /**
     * The request status shown on the pre-authorization screen. Waseel's submit "status" is only the
     * HTTP status ("OK"), so the outcome decides until a search returns the payer status:
     * cancelled first, then a validation error or a failed send, then the payer decision
     * (approved, partial, rejected), then pended, and otherwise queued.
     */
    static PreAuthorizationRequestStatus mapRequestStatus(PreAuthorizationRequest request) {
        if (Boolean.TRUE.equals(request.getIsCancelled())) {
            return PreAuthorizationRequestStatus.CANCELLED;
        }
        String status = request.getStatus();
        String outcome = request.getOutcome();
        if (isTechnicalError(status) || isTechnicalError(outcome) || containsText(status, "fail")) {
            return PreAuthorizationRequestStatus.ERROR;
        }
        PreAuthorizationStatus decision = mapStatusAndOutcome(status, outcome);
        if (decision == PreAuthorizationStatus.APPROVED) {
            return PreAuthorizationRequestStatus.APPROVED;
        }
        if (decision == PreAuthorizationStatus.PARTIAL) {
            return PreAuthorizationRequestStatus.PARTIAL;
        }
        if (decision == PreAuthorizationStatus.REJECTED) {
            return PreAuthorizationRequestStatus.REJECTED;
        }
        if (containsText(status, "pend") || containsText(outcome, "pend")) {
            return PreAuthorizationRequestStatus.PENDED;
        }
        return PreAuthorizationRequestStatus.QUEUED;
    }

    private static boolean containsText(String value, String part) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(part);
    }

    private static boolean isTechnicalError(String value) {
        return value != null && value.toLowerCase(Locale.ROOT).contains("error");
    }

    static PreAuthorizationStatus mapItemStatus(PreAuthorizationSearchItem searchItem) {
        if (searchItem == null) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        String decision = resolveItemDecisionText(searchItem);
        if (decision != null) {
            return mapStatusText(decision);
        }

        return PreAuthorizationStatus.PENDING_APPROVAL;
    }

    static String resolveItemDecisionText(PreAuthorizationSearchItem searchItem) {
        if (searchItem == null) {
            return null;
        }

        if (searchItem.itemDecision() != null
                && searchItem.itemDecision().status() != null
                && !searchItem.itemDecision().status().isBlank()) {
            return searchItem.itemDecision().status();
        }

        return firstNonBlank(searchItem.decision(), searchItem.status());
    }

    static boolean isPendingStatus(PreAuthorizationStatus status) {
        return status == PreAuthorizationStatus.PENDING_APPROVAL
                || status == PreAuthorizationStatus.PARTIAL;
    }

    static PreAuthorizationStatus mapStatusText(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        String normalized = rawStatus.trim().toLowerCase(Locale.ROOT);

        if (normalized.contains("approved")
                || normalized.contains("complete")) {
            return PreAuthorizationStatus.APPROVED;
        }

        if (normalized.contains("rejected")
                || normalized.contains("denied")) {
            return PreAuthorizationStatus.REJECTED;
        }

        if (normalized.contains("partial")) {
            return PreAuthorizationStatus.PARTIAL;
        }

        if (normalized.contains("pend")
                || normalized.contains("queue")
                || normalized.contains("processing")) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        return PreAuthorizationStatus.PENDING_APPROVAL;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }

        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }

        return null;
    }
}
