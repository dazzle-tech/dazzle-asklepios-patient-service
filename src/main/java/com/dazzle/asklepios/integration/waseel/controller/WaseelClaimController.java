package com.dazzle.asklepios.integration.waseel.controller;

import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimAccountSettlementRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimAccountSettlementResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimBatchSubmitRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimEncounterCareResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimTrackingCriteria;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimBatchSubmitResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimReturnForResubmitRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimReturnForResubmitResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimSubmissionResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimTrackingResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimTrackingSyncResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimWaseelResponseLogResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.PendingClaimInvoiceResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimStatusOption;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimUploadResponse;
import com.dazzle.asklepios.integration.waseel.service.ClaimAccountSettlementService;
import com.dazzle.asklepios.integration.waseel.service.ClaimEncounterCareService;
import com.dazzle.asklepios.integration.waseel.service.ClaimStatusRefreshService;
import com.dazzle.asklepios.integration.waseel.service.ClaimSubmissionService;
import com.dazzle.asklepios.integration.waseel.service.ClaimTrackingService;
import com.dazzle.asklepios.integration.waseel.service.ClaimTrackingSyncService;
import com.dazzle.asklepios.integration.waseel.service.ClaimWaseelResponseLogService;
import com.dazzle.asklepios.integration.waseel.service.WaseelClaimService;
import com.dazzle.asklepios.web.rest.Helper.PaginationUtil;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/patient")
@RequiredArgsConstructor
public class WaseelClaimController {

    private final ClaimSubmissionService claimSubmissionService;
    private final ClaimTrackingService claimTrackingService;
    private final ClaimTrackingSyncService claimTrackingSyncService;
    private final ClaimStatusRefreshService claimStatusRefreshService;
    private final WaseelClaimService waseelClaimService;
    private final ClaimAccountSettlementService claimAccountSettlementService;
    private final ClaimWaseelResponseLogService claimWaseelResponseLogService;
    private final ClaimEncounterCareService claimEncounterCareService;

    @GetMapping("/internal/waseel/claims/tracking")
    public ResponseEntity<Page<ClaimTrackingResponse>> getAll(
            @RequestParam(required = false) ClaimStatus status,
            @RequestParam(required = false) WaseelClaimType claimType,
            @RequestParam(required = false) WaseelClaimSubType claimSubType,
            @RequestParam(required = false) String claimReference,
            @RequestParam(required = false) String provClaimNo,
            @RequestParam(required = false) String uploadName,
            @RequestParam(required = false) String preAuthRefNo,
            @RequestParam(required = false) String encounterId,
            @RequestParam(required = false) String patientId,
            @RequestParam(required = false) String encounterNumber,
            @RequestParam(required = false) String medicalRecordNumber,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateFrom,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateTo,
            @RequestParam(required = false) Long payorId,
            @RequestParam(required = false) String payerNphiesId,
            @RequestParam(required = false) WaseelClaimStatus waseelStatus,
            @RequestParam(defaultValue = "false") boolean latestPerEncounter,
            @ParameterObject Pageable pageable
    ) {
        Page<ClaimTrackingResponse> page = claimTrackingService.findAll(
                new ClaimTrackingCriteria(
                        status,
                        claimType,
                        claimSubType,
                        claimReference,
                        provClaimNo,
                        uploadName,
                        preAuthRefNo,
                        encounterId,
                        patientId,
                        encounterNumber,
                        medicalRecordNumber,
                        encounterDateFrom,
                        encounterDateTo,
                        payorId,
                        payerNphiesId,
                        waseelStatus,
                        latestPerEncounter
                ),
                pageable
        );
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(
                ServletUriComponentsBuilder.fromCurrentRequest(),
                page
        );
        return new ResponseEntity<>(page, headers, HttpStatus.OK);
    }

    /**
     * Refreshes the open claims that match the registry search from Waseel. The claim status and
     * Waseel status filters are not applied, because those statuses are what the refresh can change.
     */
    @PostMapping("/internal/waseel/claims/tracking/sync")
    public ClaimTrackingSyncResponse syncWithWaseel(
            @RequestParam(required = false) WaseelClaimType claimType,
            @RequestParam(required = false) WaseelClaimSubType claimSubType,
            @RequestParam(required = false) String claimReference,
            @RequestParam(required = false) String provClaimNo,
            @RequestParam(required = false) String uploadName,
            @RequestParam(required = false) String preAuthRefNo,
            @RequestParam(required = false) String encounterId,
            @RequestParam(required = false) String patientId,
            @RequestParam(required = false) String encounterNumber,
            @RequestParam(required = false) String medicalRecordNumber,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateFrom,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateTo,
            @RequestParam(required = false) Long payorId,
            @RequestParam(required = false) String payerNphiesId
    ) {
        return claimTrackingSyncService.sync(new ClaimTrackingCriteria(
                null,
                claimType,
                claimSubType,
                claimReference,
                provClaimNo,
                uploadName,
                preAuthRefNo,
                encounterId,
                patientId,
                encounterNumber,
                medicalRecordNumber,
                encounterDateFrom,
                encounterDateTo,
                payorId,
                payerNphiesId,
                null,
                true
        ));
    }

    /** Waseel statuses for the registry filter, as Waseel writes them. */
    @GetMapping("/internal/waseel/claims/waseel-statuses")
    public List<WaseelClaimStatusOption> waseelStatuses() {
        return Arrays.stream(WaseelClaimStatus.values()).map(WaseelClaimStatusOption::of).toList();
    }

    @GetMapping("/internal/waseel/claims/tracking/{id}")
    public ClaimTrackingResponse getOne(@PathVariable Long id) {
        return claimTrackingService.findById(id);
    }

    @GetMapping("/internal/waseel/invoices/{financialDocumentId}/claim")
    public ClaimTrackingResponse getByInvoice(@PathVariable Long financialDocumentId) {
        return claimTrackingService.findOptionalByFinancialDocumentId(financialDocumentId).orElse(null);
    }

    @GetMapping("/internal/waseel/encounters/{encounterId}/claims")
    public List<ClaimSubmissionResponse> listByEncounter(@PathVariable Long encounterId) {
        return claimSubmissionService.listByEncounter(encounterId).stream()
                .map(this::toSubmissionResponse)
                .toList();
    }

    @PostMapping("/internal/waseel/invoices/{financialDocumentId}/claims/submit")
    public ClaimSubmissionResponse submit(
            @PathVariable Long financialDocumentId,
            @RequestParam(required = false) WaseelClaimType claimType,
            @RequestParam(required = false) WaseelClaimSubType claimSubType
    ) {
        ClaimRequest claim = claimSubmissionService.submitForInsuranceInvoice(
                financialDocumentId,
                claimType,
                claimSubType
        );
        if (claim == null) {
            throw new NotFoundAlertException(
                    "No claim was generated for invoice " + financialDocumentId,
                    "claim",
                    "claim.notGenerated"
            );
        }
        return toSubmissionResponse(claim);
    }

    @GetMapping("/internal/waseel/claims/pending-invoices")
    public Page<PendingClaimInvoiceResponse> listPendingInvoices(
            @RequestParam(required = false) Long payorId,
            @RequestParam(required = false) String payerNphiesId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant toDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate encounterDateTo,
            @RequestParam(required = false) WaseelClaimType claimType,
            @RequestParam(required = false) WaseelClaimSubType claimSubType,
            @RequestParam(required = false) String medicalRecordNumber,
            @RequestParam(required = false) String encounterNumber,
            @ParameterObject @PageableDefault(size = 20) Pageable pageable
    ) {
        return claimSubmissionService.listPendingInsuranceInvoices(
                payorId,
                payerNphiesId,
                fromDate,
                toDate,
                encounterDateFrom,
                encounterDateTo,
                claimType,
                claimSubType,
                medicalRecordNumber,
                encounterNumber,
                pageable
        );
    }

    @PostMapping("/internal/waseel/claims/return-for-resubmit")
    public ClaimReturnForResubmitResponse returnForResubmit(@RequestBody ClaimReturnForResubmitRequest request) {
        return claimSubmissionService.returnClaimsForResubmit(
                request == null ? List.of() : request.claimIds()
        );
    }

    @PostMapping("/internal/waseel/claims/submit-batch")
    public ClaimBatchSubmitResponse submitBatch(@RequestBody ClaimBatchSubmitRequest request) {
        return claimSubmissionService.submitBatchForInvoices(
                request == null ? List.of() : request.financialDocumentIds(),
                request == null ? null : request.claimType(),
                request == null ? null : request.claimSubType()
        );
    }

    @GetMapping("/internal/waseel/claims/uploads/{uploadId}")
    public WaseelClaimUploadResponse uploadSummary(@PathVariable Long uploadId) {
        return waseelClaimService.getUploadSummary(uploadId);
    }

    @PostMapping("/internal/waseel/claims/tracking/{id}/refresh")
    public ClaimTrackingResponse refreshClaimStatus(@PathVariable Long id) {
        claimStatusRefreshService.refresh(id);
        return claimTrackingService.findById(id);
    }

    /** The clinic and doctor of the claimed visit, for the claim preview. */
    @GetMapping("/internal/waseel/claims/tracking/{id}/encounter-care")
    public ClaimEncounterCareResponse getEncounterCare(@PathVariable Long id) {
        return claimEncounterCareService.find(id);
    }

    @GetMapping("/internal/waseel/claims/tracking/{id}/waseel-responses")
    public List<ClaimWaseelResponseLogResponse> getWaseelResponses(@PathVariable Long id) {
        return claimWaseelResponseLogService.findByClaim(id);
    }

    @GetMapping("/internal/waseel/claims/tracking/{id}/account-settlement")
    public ClaimAccountSettlementResponse getAccountSettlement(@PathVariable Long id) {
        return claimAccountSettlementService.preview(id);
    }

    @GetMapping("/internal/waseel/claims/tracking/{id}/account-settlement/items/{claimItemId}")
    public ClaimItemDecisionDetailResponse getAccountSettlementItem(
            @PathVariable Long id,
            @PathVariable Long claimItemId
    ) {
        return claimAccountSettlementService.itemDetail(id, claimItemId);
    }

    @PostMapping("/internal/waseel/claims/tracking/{id}/account-settlement")
    public ClaimAccountSettlementResponse settleAccount(
            @PathVariable Long id,
            @RequestBody ClaimAccountSettlementRequest request
    ) {
        return claimAccountSettlementService.settle(id, request);
    }

    private ClaimSubmissionResponse toSubmissionResponse(ClaimRequest claim) {
        return new ClaimSubmissionResponse(
                claim.getId(),
                claim.getEncounterId(),
                claim.getFinancialDocumentId(),
                claim.getPreAuthorizationId(),
                claim.getClaimType(),
                claim.getClaimSubType(),
                claim.getUploadName(),
                claim.getUploadId(),
                claim.getProvClaimNo(),
                claim.getClaimReference(),
                claim.getPreAuthRefNo(),
                claim.getTotalNet(),
                claim.getStatus(),
                claim.getOutcome(),
                claim.getMessage(),
                claim.getSubmittedAt()
        );
    }
}
