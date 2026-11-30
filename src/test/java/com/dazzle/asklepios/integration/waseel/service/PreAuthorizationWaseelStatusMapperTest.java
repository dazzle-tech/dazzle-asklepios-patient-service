package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationRequestStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PreAuthorizationWaseelStatusMapperTest {

    @Test
    void technicalErrorKeepsTheLineHeldInsteadOfRejectingIt() {
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("active", "error"))
                .isEqualTo(PreAuthorizationStatus.PENDING_APPROVAL);
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("error", null))
                .isEqualTo(PreAuthorizationStatus.PENDING_APPROVAL);
    }

    @Test
    void statusWinsOverProcessingCompleteOutcome() {
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("rejected", "Processing Complete"))
                .isEqualTo(PreAuthorizationStatus.REJECTED);
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("partial", "Processing Complete"))
                .isEqualTo(PreAuthorizationStatus.PARTIAL);
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("approved", "Processing Complete"))
                .isEqualTo(PreAuthorizationStatus.APPROVED);
        assertThat(PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome("pended", "Queued"))
                .isEqualTo(PreAuthorizationStatus.PENDING_APPROVAL);
    }

    @Test
    void submitResponseShowsItsOutcomeNotTheHttpStatus() {
        assertThat(requestStatus("OK", "Queued", false)).isEqualTo(PreAuthorizationRequestStatus.QUEUED);
        assertThat(requestStatus("OK", "Pended", false)).isEqualTo(PreAuthorizationRequestStatus.PENDED);
        assertThat(requestStatus("OK", "Error", false)).isEqualTo(PreAuthorizationRequestStatus.ERROR);
        assertThat(requestStatus("FAILED", null, false)).isEqualTo(PreAuthorizationRequestStatus.ERROR);
        assertThat(requestStatus("SUBMITTING", null, false)).isEqualTo(PreAuthorizationRequestStatus.QUEUED);
    }

    @Test
    void searchStatusShowsThePayerDecision() {
        assertThat(requestStatus("pended", "Pended", false)).isEqualTo(PreAuthorizationRequestStatus.PENDED);
        assertThat(requestStatus("approved", "Processing Complete", false)).isEqualTo(PreAuthorizationRequestStatus.APPROVED);
        assertThat(requestStatus("partial", "Processing Complete", false)).isEqualTo(PreAuthorizationRequestStatus.PARTIAL);
        assertThat(requestStatus("rejected", "Processing Complete", false)).isEqualTo(PreAuthorizationRequestStatus.REJECTED);
        assertThat(requestStatus("error", "Error", false)).isEqualTo(PreAuthorizationRequestStatus.ERROR);
    }

    @Test
    void localDecisionAndCancelAreShownToo() {
        assertThat(requestStatus("Pending Approval", null, false)).isEqualTo(PreAuthorizationRequestStatus.PENDED);
        assertThat(requestStatus("Partial", "Partial", false)).isEqualTo(PreAuthorizationRequestStatus.PARTIAL);
        assertThat(requestStatus("pended", "Pended", true)).isEqualTo(PreAuthorizationRequestStatus.CANCELLED);
    }

    private static PreAuthorizationRequestStatus requestStatus(String status, String outcome, boolean cancelled) {
        return PreAuthorizationWaseelStatusMapper.mapRequestStatus(PreAuthorizationRequest.builder()
                .status(status)
                .outcome(outcome)
                .isCancelled(cancelled)
                .build());
    }
}
