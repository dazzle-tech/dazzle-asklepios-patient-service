package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimEncounterCopyDiagnosticOrderTestReport;
import com.dazzle.asklepios.domain.ClaimEncounterCopyDiagnosticOrderTestResult;
import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.DiagnosticOrderTest;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.enumeration.DiagnosticOrderTestStatus;
import com.dazzle.asklepios.domain.enumeration.DiagnosticStatus;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentStatus;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentSubtype;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PendingClaimHistory;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalItem;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimBatchSubmitResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimReturnForResubmitResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimSubmissionResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimValidationError;
import com.dazzle.asklepios.integration.waseel.dto.claim.PendingClaimInvoiceResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimUploadRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimUploadResponse;
import com.dazzle.asklepios.integration.waseel.event.InsuranceInvoiceIssuedEvent;
import com.dazzle.asklepios.client.setup.dto.NphiesPayerDTO;
import com.dazzle.asklepios.client.setup.dto.PayorDTO;
import com.dazzle.asklepios.repository.ClaimEncounterCopyDiagnosticOrderTestReportRepository;
import com.dazzle.asklepios.repository.ClaimEncounterCopyDiagnosticOrderTestResultRepository;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.DiagnosticOrderTestRepository;
import com.dazzle.asklepios.repository.FinancialDocumentItemRepository;
import com.dazzle.asklepios.repository.FinancialDocumentRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.ClaimSettlementMembershipService;
import com.dazzle.asklepios.service.ClaimSettlementNumberService;
import com.dazzle.asklepios.service.PatientActivityService;
import com.dazzle.asklepios.service.helper.NphiesPayerHelper;
import com.dazzle.asklepios.service.helper.PayorHelper;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
public class ClaimSubmissionService {

    private static final List<ClaimStatus> ACTIVE_STATUSES = List.of(
            ClaimStatus.SUBMITTING,
            ClaimStatus.SUBMITTED,
            ClaimStatus.ACCEPTED
    );

    private static final List<FinancialDocumentStatus> CLAIMABLE_INVOICE_STATUSES = List.of(
            FinancialDocumentStatus.ISSUED,
            FinancialDocumentStatus.PARTIALLY_PAID,
            FinancialDocumentStatus.PAID,
            FinancialDocumentStatus.POSTED
    );

    private final ClaimRequestBuilderService claimRequestBuilderService;
    private final WaseelClaimService waseelClaimService;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final FinancialDocumentRepository financialDocumentRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimItemRepository claimItemRepository;
    private final ObjectMapper objectMapper;
    private final ClaimPayloadValidationService claimPayloadValidationService;
    private final ClaimStatusRefreshService claimStatusRefreshService;
    private final ClaimSettlementNumberService claimSettlementNumberService;
    private final ClaimSettlementMembershipService claimSettlementMembershipService;
    private final NphiesPayerHelper nphiesPayerHelper;
    private final PayorHelper payorHelper;
    private final ClaimSubmissionService self;
    private final PatientRepository patientRepository;
    private final FinancialDocumentItemRepository financialDocumentItemRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final DiagnosticOrderTestRepository diagnosticOrderTestRepository;
    private final ClaimEncounterCopyDiagnosticOrderTestResultRepository claimEncounterCopyDiagnosticOrderTestResultRepository;
    private final ClaimEncounterCopyDiagnosticOrderTestReportRepository claimEncounterCopyDiagnosticOrderTestReportRepository;
    private final WaseelClaimClassification waseelClaimClassification;
    private final PatientActivityService patientActivityService;

    public ClaimSubmissionService(
            ClaimRequestBuilderService claimRequestBuilderService,
            WaseelClaimService waseelClaimService,
            EncounterInsuranceEligibilityService encounterInsuranceEligibilityService,
            FinancialDocumentRepository financialDocumentRepository,
            PatientEncounterRepository patientEncounterRepository,
            PatientInsuranceRepository patientInsuranceRepository,
            ClaimRequestRepository claimRequestRepository,
            ClaimItemRepository claimItemRepository,
            ObjectMapper objectMapper,
            ClaimPayloadValidationService claimPayloadValidationService,
            ClaimStatusRefreshService claimStatusRefreshService,
            ClaimSettlementNumberService claimSettlementNumberService,
            ClaimSettlementMembershipService claimSettlementMembershipService,
            NphiesPayerHelper nphiesPayerHelper,
            PayorHelper payorHelper,
            @Lazy ClaimSubmissionService self,
            PatientRepository patientRepository,
            FinancialDocumentItemRepository financialDocumentItemRepository,
            PatientServiceAndProductRepository patientServiceAndProductRepository,
            DiagnosticOrderTestRepository diagnosticOrderTestRepository,
            ClaimEncounterCopyDiagnosticOrderTestResultRepository claimEncounterCopyDiagnosticOrderTestResultRepository,
            ClaimEncounterCopyDiagnosticOrderTestReportRepository claimEncounterCopyDiagnosticOrderTestReportRepository,
            WaseelClaimClassification waseelClaimClassification,
            PatientActivityService patientActivityService
    ) {
        this.claimRequestBuilderService = claimRequestBuilderService;
        this.waseelClaimService = waseelClaimService;
        this.encounterInsuranceEligibilityService = encounterInsuranceEligibilityService;
        this.financialDocumentRepository = financialDocumentRepository;
        this.patientEncounterRepository = patientEncounterRepository;
        this.patientInsuranceRepository = patientInsuranceRepository;
        this.claimRequestRepository = claimRequestRepository;
        this.claimItemRepository = claimItemRepository;
        this.objectMapper = objectMapper;
        this.claimPayloadValidationService = claimPayloadValidationService;
        this.claimStatusRefreshService = claimStatusRefreshService;
        this.claimSettlementNumberService = claimSettlementNumberService;
        this.claimSettlementMembershipService = claimSettlementMembershipService;
        this.nphiesPayerHelper = nphiesPayerHelper;
        this.payorHelper = payorHelper;
        this.self = self;
        this.patientRepository = patientRepository;
        this.financialDocumentItemRepository = financialDocumentItemRepository;
        this.patientServiceAndProductRepository = patientServiceAndProductRepository;
        this.diagnosticOrderTestRepository = diagnosticOrderTestRepository;
        this.claimEncounterCopyDiagnosticOrderTestResultRepository = claimEncounterCopyDiagnosticOrderTestResultRepository;
        this.claimEncounterCopyDiagnosticOrderTestReportRepository = claimEncounterCopyDiagnosticOrderTestReportRepository;
        this.waseelClaimClassification = waseelClaimClassification;
        this.patientActivityService = patientActivityService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInsuranceInvoiceIssued(InsuranceInvoiceIssuedEvent event) {
        if (event == null
                || event.encounterId() == null
                || event.financialDocumentId() == null) {
            return;
        }

        log.info(
                "[CLAIM_SUBMIT] Insurance invoice issued for encounterId={} documentId={}. "
                        + "Automatic Waseel claim submission is disabled — submit from Claims screen.",
                event.encounterId(),
                event.financialDocumentId()
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public ClaimRequest submitForInsuranceInvoice(Long financialDocumentId) {
        return submitForInsuranceInvoice(financialDocumentId, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public ClaimRequest submitForInsuranceInvoice(
            Long financialDocumentId,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {
        return submitForInsuranceInvoice(financialDocumentId, claimType, claimSubType, true);
    }

    /**
     * Same Waseel upload as one invoice. Batch submission passes {@code assignSettlement=false}
     * so accepted claims from that click can share one settlement number afterwards.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public ClaimRequest submitForInsuranceInvoice(
            Long financialDocumentId,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType,
            boolean assignSettlement
    ) {
        FinancialDocument invoice = financialDocumentRepository.findById(financialDocumentId)
                .orElseThrow(() -> new BadRequestAlertException(
                        "Insurance invoice not found",
                        "claim",
                        "invoice.notFound"
                ));

        if (invoice.getDocumentType() != FinancialDocumentType.INVOICE
                || invoice.getDocumentSubtype() != FinancialDocumentSubtype.INSURANCE_CLAIM) {
            throw new BadRequestAlertException(
                    "Only finalized insurance claim invoices can generate Waseel claims",
                    "claim",
                    "invoice.subtype.invalid"
            );
        }

        if (!encounterInsuranceEligibilityService.isInsuranceEncounter(invoice.getEncounterId())) {
            log.info(
                    "[CLAIM_SUBMIT] Skipping claim for non-insurance encounterId={}",
                    invoice.getEncounterId()
            );
            return null;
        }

        WaseelClaimType resolvedType = claimType;
        WaseelClaimSubType resolvedSubType = claimSubType;
        ClaimRequest previous = claimRequestRepository
                .findFirstByFinancialDocumentIdOrderByIdDesc(invoice.getId())
                .orElse(null);
        if (resolvedType == null && previous != null) {
            resolvedType = previous.getClaimType();
        }
        if (resolvedSubType == null && previous != null) {
            resolvedSubType = previous.getClaimSubType();
        }
        if (resolvedType == null) {
            resolvedType = WaseelClaimType.PROFESSIONAL;
        }
        if (resolvedSubType == null) {
            PatientEncounter encounter = patientEncounterRepository.findById(invoice.getEncounterId())
                    .orElse(null);
            resolvedSubType = waseelClaimClassification.resolveSubType(
                    resolvedType,
                    encounter == null ? null : encounter.getEncounterType()
            );
        }

        if (hasActiveClaimForType(invoice.getId(), resolvedType)) {
            log.info(
                    "[CLAIM_SUBMIT] Claim already submitted for invoiceId={} type={} — skipping",
                    invoice.getId(),
                    resolvedType
            );
            return claimRequestRepository
                    .findFirstByFinancialDocumentIdAndClaimTypeOrderByIdDesc(invoice.getId(), resolvedType)
                    .orElse(null);
        }

        ClaimRequestBuilderService.ClaimBuildResult built =
                claimRequestBuilderService.buildForInsuranceInvoice(invoice, resolvedType, resolvedSubType);

        String uploadName = ensureUniqueUploadName(built.uploadName());
        WaseelClaimRequest claimModel = built.claimRequest();

        WaseelClaimUploadRequest uploadRequest = new WaseelClaimUploadRequest(
                uploadName,
                null,
                List.of(claimModel)
        );
        String requestJson = toJson(uploadRequest);

        ClaimRequest claimRequest = persistDraft(
                invoice,
                built,
                uploadName,
                requestJson,
                claimModel
        );

        List<ClaimValidationError> validationErrors = claimPayloadValidationService.validate(claimModel);
        if (!validationErrors.isEmpty()) {
            claimRequest.setValidationErrorsJson(toJson(validationErrors));
            claimRequest.setStatus(ClaimStatus.REJECTED);
            claimRequest.setOutcome("NOT_ACCEPTED");
            claimRequest.setMessage(buildValidationFailureMessage(validationErrors));
            claimSettlementNumberService.applyOutcome(claimRequest);
            ClaimRequest rejected = claimRequestRepository.save(claimRequest);
            patientActivityService.recordClaimStatus(rejected);
            return rejected;
        }

        try {
            WaseelClaimUploadResponse response = waseelClaimService.uploadClaims(uploadRequest);
            String responseJson = toJson(response);

            applyUploadOutcome(claimRequest, response, responseJson);
            claimRequest.setSubmittedAt(Instant.now());
            claimRequest = claimRequestRepository.save(claimRequest);

            return claimStatusRefreshService.refresh(claimRequest.getId(), assignSettlement);

        } catch (HttpStatusCodeException ex) {
            String details = buildWaseelFailureMessage(
                    ex.getStatusCode().value(),
                    ex.getResponseBodyAsString(),
                    ex.getMessage()
            );
            // Persist FAILED in this transaction and return (do not rethrow — avoids rolling back the audit row).
            return markFailed(claimRequest, requestJson, details);

        } catch (RestClientException ex) {
            String details = "Failed to upload claim to Waseel: " + ex.getMessage();
            return markFailed(claimRequest, requestJson, details);
        }
    }

    @Transactional(readOnly = true)
    public List<ClaimRequest> listByEncounter(Long encounterId) {
        return claimRequestRepository.findByEncounterIdOrderByIdDesc(encounterId);
    }

    @Transactional(readOnly = true)
    public List<PendingClaimInvoiceResponse> listPendingInsuranceInvoices(
            Long payorId,
            Instant fromDate,
            Instant toDate
    ) {
        return listPendingInsuranceInvoices(payorId, null, fromDate, toDate, null, null, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<PendingClaimInvoiceResponse> listPendingInsuranceInvoices(
            Long payorId,
            String payerNphiesId,
            Instant fromDate,
            Instant toDate
    ) {
        return listPendingInsuranceInvoices(payorId, payerNphiesId, fromDate, toDate, null, null, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<PendingClaimInvoiceResponse> listPendingInsuranceInvoices(
            Long payorId,
            String payerNphiesId,
            Instant fromDate,
            Instant toDate,
            LocalDate encounterDateFrom,
            LocalDate encounterDateTo,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType,
            String medicalRecordNumber,
            String encounterNumber
    ) {
        waseelClaimClassification.assertTypeAndOptionalSubType(claimType, claimSubType);

        Instant from = fromDate != null ? fromDate : Instant.EPOCH;
        Instant to = toDate != null ? toDate : Instant.parse("9999-12-31T00:00:00Z");
        Long linkedPayorId = payorHelper.resolvePayorId(payorId, payerNphiesId);
        Long resolvedPayorId = linkedPayorId != null
                ? linkedPayorId
                : (payorId != null && payorId > 0 ? payorId : -1L);
        List<String> nphiesIds = resolvePayerNphiesIds(
                linkedPayorId != null ? linkedPayorId : payorId,
                payerNphiesId
        );
        boolean useNphiesFilter = nphiesIds.stream().anyMatch(id -> id != null && !id.isBlank());

        String mrn = claimSearchToken(medicalRecordNumber);
        String encounterNo = claimSearchToken(encounterNumber);

        log.info(
                "[CLAIM_BATCH] Listing pending invoices payorId={} payerNphiesId={} nphiesIds={} from={} to={} type={} subType={} encounterDateFrom={} encounterDateTo={} mrn={} encounterNumber={}",
                payorId,
                payerNphiesId,
                nphiesIds,
                from,
                to,
                claimType,
                claimSubType,
                encounterDateFrom,
                encounterDateTo,
                mrn,
                encounterNo
        );

        List<FinancialDocument> invoices = financialDocumentRepository.findPendingInsuranceClaimInvoices(
                        useNphiesFilter ? 1 : 0,
                        resolvedPayorId,
                        nphiesIds,
                        from,
                        to,
                        encounterDateFrom,
                        encounterDateTo,
                        CLAIMABLE_INVOICE_STATUSES.stream().map(Enum::name).toList(),
                        ACTIVE_STATUSES.stream().map(Enum::name).toList(),
                        claimType.name(),
                        mrn,
                        encounterNo
                )
                .stream()
                .filter(invoice -> belongsToSelectedPayor(invoice, resolvedPayorId, nphiesIds, useNphiesFilter))
                .toList();

        invoices = excludeActivelyGrouped(invoices, claimType);

        return toPendingClaimInvoiceResponses(invoices, claimType, claimSubType);
    }

    @Transactional(readOnly = true)
    public Page<PendingClaimInvoiceResponse> listPendingInsuranceInvoices(
            Long payorId,
            String payerNphiesId,
            Instant fromDate,
            Instant toDate,
            LocalDate encounterDateFrom,
            LocalDate encounterDateTo,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType,
            String medicalRecordNumber,
            String encounterNumber,
            Pageable pageable
    ) {
        List<PendingClaimInvoiceResponse> rows = claimType == null
                ? listPendingForAllClaimTypes(
                        payorId,
                        payerNphiesId,
                        fromDate,
                        toDate,
                        encounterDateFrom,
                        encounterDateTo,
                        claimSubType,
                        medicalRecordNumber,
                        encounterNumber
                )
                : listPendingInsuranceInvoices(
                        payorId,
                        payerNphiesId,
                        fromDate,
                        toDate,
                        encounterDateFrom,
                        encounterDateTo,
                        claimType,
                        claimSubType,
                        medicalRecordNumber,
                        encounterNumber
                );
        Page<PendingClaimInvoiceResponse> page = toPage(rows, pageable);
        log.info(
                "[CLAIM_BATCH] Pending invoices page={} size={} returned={} total={}",
                page.getNumber(),
                page.getSize(),
                page.getNumberOfElements(),
                page.getTotalElements()
        );
        return page;
    }

    /**
     * No claim type means all claim types: one row per invoice and claim type it can still be claimed under,
     * newest first, with the rows of one invoice together. A sub type belongs to one claim type, so none is taken.
     */
    private List<PendingClaimInvoiceResponse> listPendingForAllClaimTypes(
            Long payorId,
            String payerNphiesId,
            Instant fromDate,
            Instant toDate,
            LocalDate encounterDateFrom,
            LocalDate encounterDateTo,
            WaseelClaimSubType claimSubType,
            String medicalRecordNumber,
            String encounterNumber
    ) {
        if (claimSubType != null) {
            throw new BadRequestAlertException(
                    "Select a claim type to filter by sub type.",
                    "claim",
                    "claim.subTypeNeedsClaimType"
            );
        }

        return Stream.of(WaseelClaimType.values())
                .flatMap(claimType -> listPendingInsuranceInvoices(
                        payorId,
                        payerNphiesId,
                        fromDate,
                        toDate,
                        encounterDateFrom,
                        encounterDateTo,
                        claimType,
                        null,
                        medicalRecordNumber,
                        encounterNumber
                ).stream())
                .sorted(Comparator
                        .comparing(PendingClaimInvoiceResponse::createdDate,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PendingClaimInvoiceResponse::financialDocumentId,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PendingClaimInvoiceResponse::claimType,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private String claimSearchToken(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        return value.trim()
                .toLowerCase()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public ClaimBatchSubmitResponse submitBatchForInvoices(
            List<Long> financialDocumentIds,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {
        waseelClaimClassification.assertTypeAndSubType(claimType, claimSubType);

        if (financialDocumentIds == null || financialDocumentIds.isEmpty()) {
            throw new BadRequestAlertException(
                    "Select at least one insurance invoice to submit.",
                    "claim",
                    "claim.batch.empty"
            );
        }

        List<Long> uniqueIds = financialDocumentIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        claimSettlementMembershipService.assertNotInActiveSettlement(uniqueIds, claimType);

        Set<Long> payorIds = new LinkedHashSet<>();
        Set<String> nphiesKeys = new LinkedHashSet<>();
        Set<Long> blockedInvoiceIds = invoicesWithUnapprovedDiagnosticResults(uniqueIds, claimType);

        for (Long financialDocumentId : uniqueIds) {
            FinancialDocument invoice = loadClaimableInsuranceInvoice(financialDocumentId, claimType);

            if (blockedInvoiceIds.contains(invoice.getId())) {
                throw new BadRequestAlertException(
                        "Invoice " + invoice.getDocumentNumber()
                                + " has a test result that is not Result Approved.",
                        "claim",
                        "claim.resultsNotApproved"
                );
            }

            if (hasActiveClaimForType(invoice.getId(), claimType)) {
                throw new BadRequestAlertException(
                        "Invoice " + invoice.getDocumentNumber()
                                + " already has an active " + claimType.name() + " claim.",
                        "claim",
                        "claim.alreadySubmitted"
                );
            }

            Long payorId = resolvePayorId(invoice.getEncounterId());
            if (payorId != null) {
                payorIds.add(payorId);
            }

            String nphiesId = resolveEncounterPayerNphiesId(invoice.getEncounterId());
            if (nphiesId != null) {
                nphiesKeys.add(nphiesId);
            }
        }

        if (payorIds.size() > 1 || nphiesKeys.size() > 1) {
            throw new BadRequestAlertException(
                    "All selected invoices must belong to the same payor for a monthly claim batch.",
                    "claim",
                    "claim.batch.payorMismatch"
            );
        }

        List<ClaimRequest> claimRequests = new ArrayList<>();
        for (Long financialDocumentId : uniqueIds) {
            ClaimRequest claim = self.submitForInsuranceInvoice(
                    financialDocumentId,
                    claimType,
                    claimSubType,
                    false
            );
            if (claim != null) {
                claimRequests.add(claim);
            }
        }

        if (claimRequests.isEmpty()) {
            throw new BadRequestAlertException(
                    "No claim was generated for the selected invoices.",
                    "claim",
                    "claim.notGenerated"
            );
        }

        claimSettlementNumberService.assignSharedSettlement(claimRequests);

        return toBatchResponse(
                null,
                null,
                batchOutcome(claimRequests),
                batchMessage(claimRequests),
                claimRequests
        );
    }

    /**
     * Submitted and accepted claims stay off the monthly batch.
     * Moving them back to draft uses that same rule so the invoice can be resubmitted.
     */
    @Transactional
    public ClaimReturnForResubmitResponse returnClaimsForResubmit(List<Long> claimIds) {
        List<Long> ids = claimIds == null
                ? List.of()
                : claimIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            throw new BadRequestAlertException(
                    "Select at least one claim",
                    "claim",
                    "claim.ids.required"
            );
        }

        List<ClaimRequest> returnable = new ArrayList<>();
        for (ClaimRequest claim : claimRequestRepository.findAllById(ids)) {
            if (canReturnForResubmit(claim)) {
                claim.setStatus(ClaimStatus.DRAFT);
                claim.setSettlementNo(null);
                claim.setMessage("Returned to the monthly claim batch for resubmit");
                claimSettlementMembershipService.releaseClaim(
                        claim,
                        "Returned to the monthly claim batch for resubmit"
                );
                returnable.add(claim);
            }
        }

        if (returnable.isEmpty()) {
            throw new BadRequestAlertException(
                    "Only submitting, submitted, or accepted claims that are not settled can be returned for resubmit",
                    "claim",
                    "claim.notReturnable"
            );
        }

        claimRequestRepository.saveAll(returnable);
        return new ClaimReturnForResubmitResponse(returnable.size(), ids.size() - returnable.size());
    }

    /** Submitting, submitted or accepted claims whose account is not settled go back to the monthly batch. */
    public static boolean canReturnForResubmit(ClaimRequest claim) {
        return claim.getSettledAt() == null && claim.getStatus() != null && ACTIVE_STATUSES.contains(claim.getStatus());
    }

    private FinancialDocument loadClaimableInsuranceInvoice(Long financialDocumentId, WaseelClaimType claimType) {
        FinancialDocument invoice = financialDocumentRepository.findById(financialDocumentId)
                .orElseThrow(() -> new BadRequestAlertException(
                        "Insurance invoice not found",
                        "claim",
                        "invoice.notFound"
                ));

        if (invoice.getDocumentType() != FinancialDocumentType.INVOICE
                || invoice.getDocumentSubtype() != FinancialDocumentSubtype.INSURANCE_CLAIM) {
            throw new BadRequestAlertException(
                    "Only insurance claim invoices can be submitted to Waseel.",
                    "claim",
                    "invoice.subtype.invalid"
            );
        }

        if (!CLAIMABLE_INVOICE_STATUSES.contains(invoice.getStatus())) {
            throw new BadRequestAlertException(
                    "Invoice " + invoice.getDocumentNumber() + " is not finalized for claim submission.",
                    "claim",
                    "invoice.notFinalized"
            );
        }

        if (claimRequestRepository.existsByFinancialDocumentIdAndClaimTypeAndSettledAtIsNotNull(invoice.getId(), claimType)) {
            throw new BadRequestAlertException(
                    "Invoice " + invoice.getDocumentNumber() + " has a settled " + claimType.waseelCode()
                            + " claim account and cannot be resubmitted under that claim type.",
                    "claim",
                    "invoice.settled"
            );
        }

        if (!encounterInsuranceEligibilityService.isInsuranceEncounter(invoice.getEncounterId())) {
            throw new BadRequestAlertException(
                    "Encounter " + invoice.getEncounterId() + " is not an insurance visit.",
                    "claim",
                    "encounter.notInsurance"
            );
        }

        return invoice;
    }

    private boolean belongsToSelectedPayor(
            FinancialDocument invoice,
            Long selectedPayorId,
            List<String> nphiesIds,
            boolean useNphiesFilter
    ) {
        return patientEncounterRepository.findById(invoice.getEncounterId())
                .map(PatientEncounter::getPatientInsuranceId)
                .flatMap(patientInsuranceRepository::findById)
                .map(insurance -> {
                    Long linkedPayorId = payorHelper.resolvePayorId(
                            insurance.getPayorId(),
                            insurance.getPayerNphiesId()
                    );
                    boolean samePayor = selectedPayorId != null
                            && selectedPayorId > 0
                            && (selectedPayorId.equals(insurance.getPayorId())
                            || selectedPayorId.equals(linkedPayorId));
                    String insuranceNphiesId = insurance.getPayerNphiesId();
                    boolean sameCompany = useNphiesFilter
                            && insuranceNphiesId != null
                            && nphiesIds.contains(insuranceNphiesId.toLowerCase(java.util.Locale.ROOT));
                    return samePayor || sameCompany;
                })
                .orElse(false);
    }

    private String resolveEncounterPayerNphiesId(Long encounterId) {
        return patientEncounterRepository.findById(encounterId)
                .map(PatientEncounter::getPatientInsuranceId)
                .flatMap(patientInsuranceRepository::findById)
                .map(PatientInsurance::getPayerNphiesId)
                .filter(value -> value != null && !value.isBlank())
                .map(value -> value.trim().toLowerCase(java.util.Locale.ROOT))
                .orElse(null);
    }

    private Long resolvePayorId(Long encounterId) {
        return patientEncounterRepository.findById(encounterId)
                .map(PatientEncounter::getPatientInsuranceId)
                .flatMap(patientInsuranceRepository::findById)
                .map(insurance -> payorHelper.resolvePayorId(
                        insurance.getPayorId(),
                        insurance.getPayerNphiesId()
                ))
                .orElse(null);
    }

    private List<String> resolvePayerNphiesIds(Long payorId, String payerNphiesId) {
        LinkedHashSet<String> nphiesIds = new LinkedHashSet<>();
        addNphiesId(nphiesIds, payerNphiesId);

        if (payorId != null) {
            nphiesIds.add(String.valueOf(payorId));

            NphiesPayerDTO nphiesPayer = nphiesPayerHelper.findById(payorId);
            addNphiesId(nphiesIds, nphiesPayer == null ? null : nphiesPayer.nphiesId());

            PayorDTO payor = payorHelper.findPayor(payorId, null);
            addNphiesId(nphiesIds, payor == null ? null : payor.nphiesId());
        }

        if (nphiesIds.isEmpty()) {
            return List.of("");
        }

        return nphiesIds.stream()
                .map(id -> id.toLowerCase(java.util.Locale.ROOT))
                .distinct()
                .toList();
    }

    private void addNphiesId(Set<String> nphiesIds, String nphiesId) {
        if (nphiesId != null && !nphiesId.isBlank()) {
            nphiesIds.add(nphiesId.trim());
        }
    }

    private Page<PendingClaimInvoiceResponse> toPage(
            List<PendingClaimInvoiceResponse> rows,
            Pageable pageable
    ) {
        if (pageable == null || pageable.isUnpaged()) {
            return new PageImpl<>(rows);
        }

        int total = rows.size();
        int start = (int) Math.min(pageable.getOffset(), total);
        int end = Math.min(start + pageable.getPageSize(), total);
        return new PageImpl<>(List.copyOf(rows.subList(start, end)), pageable, total);
    }

    private List<PendingClaimInvoiceResponse> toPendingClaimInvoiceResponses(
            List<FinancialDocument> invoices,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {
        if (invoices == null || invoices.isEmpty()) {
            return List.of();
        }

        List<Long> invoiceIds = invoices.stream()
                .map(FinancialDocument::getId)
                .filter(Objects::nonNull)
                .toList();
        List<Long> encounterIds = invoices.stream()
                .map(FinancialDocument::getEncounterId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<Long> patientIds = invoices.stream()
                .map(FinancialDocument::getPatientId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<Long, List<FinancialDocumentItem>> itemsByInvoiceId = financialDocumentItemRepository
                .findByDocument_IdIn(invoiceIds)
                .stream()
                .collect(Collectors.groupingBy(
                        item -> item.getDocument() == null ? -1L : item.getDocument().getId(),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        List<Long> pspIds = itemsByInvoiceId.values().stream()
                .flatMap(List::stream)
                .map(FinancialDocumentItem::getPatientServiceProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<Long, PatientServiceAndProduct> productsById = pspIds.isEmpty()
                ? Map.of()
                : patientServiceAndProductRepository.findAllById(pspIds).stream()
                .filter(product -> product.getId() != null)
                .collect(Collectors.toMap(PatientServiceAndProduct::getId, Function.identity()));

        Map<Long, PatientEncounter> encountersById = encounterIds.isEmpty()
                ? Map.of()
                : patientEncounterRepository.findAllById(encounterIds).stream()
                .filter(encounter -> encounter.getId() != null)
                .collect(Collectors.toMap(PatientEncounter::getId, Function.identity()));

        Map<Long, Patient> patientsById = patientIds.isEmpty()
                ? Map.of()
                : patientRepository.findAllById(patientIds).stream()
                .filter(patient -> patient.getId() != null)
                .collect(Collectors.toMap(Patient::getId, Function.identity()));

        Set<Long> unapprovedOrderTestIds = unapprovedDiagnosticOrderTestIds(productsById.values());
        Set<Long> serviceProductIdsWithResult = serviceProductIdsWithClaimResult(productsById.values());
        Map<Long, ClaimRequest> latestClaims = latestClaimByInvoice(invoiceIds, claimType);

        List<PendingClaimInvoiceResponse> results = new ArrayList<>();
        for (FinancialDocument invoice : invoices) {
            PatientEncounter encounter = encountersById.get(invoice.getEncounterId());
            EncounterType encounterType = encounter == null ? null : encounter.getEncounterType();
            WaseelClaimSubType subType =
                    waseelClaimClassification.matchingSubType(encounterType, claimType, claimSubType);
            if (subType == null) {
                continue;
            }

            List<FinancialDocumentItem> matchingItems = waseelClaimClassification.claimableItems(
                    invoice.getId(),
                    itemsByInvoiceId.getOrDefault(invoice.getId(), List.of()),
                    productsById,
                    claimType
            );

            if (matchingItems.isEmpty()) {
                continue;
            }

            BigDecimal matchingNet = matchingItems.stream()
                    .map(FinancialDocumentItem::getInsuranceShareAmount)
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (matchingNet.signum() == 0) {
                matchingNet = matchingItems.stream()
                        .map(FinancialDocumentItem::getNetAmount)
                        .filter(Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
            }

            results.add(new PendingClaimInvoiceResponse(
                    invoice.getId(),
                    invoice.getDocumentNumber(),
                    invoice.getEncounterId(),
                    encounter,
                    encounterType,
                    invoice.getPatientId(),
                    patientsById.get(invoice.getPatientId()),
                    resolvePayorId(invoice.getEncounterId()),
                    invoice.getClaimReference(),
                    invoice.getTotalAmount(),
                    invoice.getCurrency() == null ? null : invoice.getCurrency().name(),
                    invoice.getCreatedDate(),
                    claimType,
                    subType,
                    matchingItems.size(),
                    matchingNet.setScale(2, RoundingMode.HALF_UP),
                    !hasUnapprovedDiagnosticResult(
                            matchingItems, productsById, unapprovedOrderTestIds, serviceProductIdsWithResult),
                    claimHistory(latestClaims.get(invoice.getId())),
                    claimHistory(latestClaims.get(invoice.getId())).label(),
                    claimHistoryMessage(latestClaims.get(invoice.getId()))
            ));
        }

        return results;
    }

    private Set<Long> unapprovedDiagnosticOrderTestIds(Collection<PatientServiceAndProduct> products) {
        List<Long> orderTestIds = products.stream()
                .filter(this::isDiagnosticItem)
                .map(PatientServiceAndProduct::getSourceId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (orderTestIds.isEmpty()) {
            return Set.of();
        }

        Map<Long, DiagnosticOrderTest> testsById = diagnosticOrderTestRepository.findAllById(orderTestIds).stream()
                .filter(test -> test.getId() != null)
                .collect(Collectors.toMap(DiagnosticOrderTest::getId, Function.identity(), (a, b) -> a));

        Set<Long> unapproved = new HashSet<>();
        for (Long orderTestId : orderTestIds) {
            if (!isResultApproved(testsById.get(orderTestId))) {
                unapproved.add(orderTestId);
            }
        }
        return unapproved;
    }

    private boolean isDiagnosticItem(PatientServiceAndProduct product) {
        return product != null && product.getDiagnosticTestId() != null;
    }

    private boolean isResultApproved(DiagnosticOrderTest test) {
        return test != null
                && test.getStatus() != DiagnosticOrderTestStatus.CANCELLED
                && test.getProcessingStatus() == DiagnosticStatus.RESULT_APPROVED;
    }

    private boolean hasUnapprovedDiagnosticResult(
            List<FinancialDocumentItem> items,
            Map<Long, PatientServiceAndProduct> productsById,
            Set<Long> unapprovedOrderTestIds,
            Set<Long> serviceProductIdsWithResult
    ) {
        return items.stream()
                .map(item -> item.getPatientServiceProductId() == null
                        ? null
                        : productsById.get(item.getPatientServiceProductId()))
                .filter(this::isDiagnosticItem)
                .anyMatch(product -> product.getSourceId() == null
                        ? !serviceProductIdsWithResult.contains(product.getId())
                        : unapprovedOrderTestIds.contains(product.getSourceId()));
    }

    /**
     * Laboratory / radiology lines ordered from Service and Products have no order test to approve.
     * A result or report entered for them on the claim encounter copy counts as approved.
     */
    private Set<Long> serviceProductIdsWithClaimResult(Collection<PatientServiceAndProduct> products) {
        List<Long> serviceProductIds = products.stream()
                .filter(this::isDiagnosticItem)
                .filter(product -> product.getSourceId() == null)
                .map(PatientServiceAndProduct::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (serviceProductIds.isEmpty()) {
            return Set.of();
        }

        Set<Long> withResult = new HashSet<>();
        claimEncounterCopyDiagnosticOrderTestResultRepository.findByPatientServiceProductIdIn(serviceProductIds)
                .stream()
                .map(ClaimEncounterCopyDiagnosticOrderTestResult::getPatientServiceProductId)
                .forEach(withResult::add);
        claimEncounterCopyDiagnosticOrderTestReportRepository.findByPatientServiceProductIdIn(serviceProductIds)
                .stream()
                .map(ClaimEncounterCopyDiagnosticOrderTestReport::getPatientServiceProductId)
                .forEach(withResult::add);
        return withResult;
    }

    private Set<Long> invoicesWithUnapprovedDiagnosticResults(
            List<Long> invoiceIds,
            WaseelClaimType claimType
    ) {
        if (invoiceIds.isEmpty()) {
            return Set.of();
        }

        Map<Long, List<FinancialDocumentItem>> itemsByInvoiceId = financialDocumentItemRepository
                .findByDocument_IdIn(invoiceIds)
                .stream()
                .filter(item -> item.getDocument() != null && item.getDocument().getId() != null)
                .collect(Collectors.groupingBy(item -> item.getDocument().getId()));

        List<Long> productIds = itemsByInvoiceId.values().stream()
                .flatMap(List::stream)
                .map(FinancialDocumentItem::getPatientServiceProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, PatientServiceAndProduct> productsById = productIds.isEmpty()
                ? Map.of()
                : patientServiceAndProductRepository.findAllById(productIds).stream()
                .filter(product -> product.getId() != null)
                .collect(Collectors.toMap(PatientServiceAndProduct::getId, Function.identity(), (a, b) -> a));

        Set<Long> unapprovedOrderTestIds = unapprovedDiagnosticOrderTestIds(productsById.values());
        Set<Long> serviceProductIdsWithResult = serviceProductIdsWithClaimResult(productsById.values());
        Set<Long> blocked = new HashSet<>();
        itemsByInvoiceId.forEach((invoiceId, items) -> {
            List<FinancialDocumentItem> claimItems = waseelClaimClassification.claimableItems(
                    invoiceId,
                    items,
                    productsById,
                    claimType
            );
            if (hasUnapprovedDiagnosticResult(
                    claimItems, productsById, unapprovedOrderTestIds, serviceProductIdsWithResult)) {
                blocked.add(invoiceId);
            }
        });
        return blocked;
    }

    private boolean hasActiveClaimForType(Long financialDocumentId, WaseelClaimType claimType) {
        if (financialDocumentId == null || claimType == null) {
            return false;
        }
        if (claimRequestRepository.existsByFinancialDocumentIdAndClaimTypeAndStatusIn(
                financialDocumentId,
                claimType,
                ACTIVE_STATUSES
        )) {
            return true;
        }
        return claimType == WaseelClaimType.PROFESSIONAL
                && claimRequestRepository.existsByFinancialDocumentIdAndClaimTypeIsNullAndStatusIn(
                financialDocumentId,
                ACTIVE_STATUSES
        );
    }

    private ClaimBatchSubmitResponse toBatchResponse(
            String uploadName,
            Long uploadId,
            String outcome,
            String message,
            List<ClaimRequest> claimRequests
    ) {
        List<ClaimSubmissionResponse> claims = claimRequests.stream()
                .map(this::toSubmissionResponse)
                .toList();

        return new ClaimBatchSubmitResponse(
                uploadName,
                uploadId,
                outcome,
                message,
                claims.size(),
                claims
        );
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

    private ClaimRequest persistDraft(
            FinancialDocument invoice,
            ClaimRequestBuilderService.ClaimBuildResult built,
            String uploadName,
            String requestJson,
            WaseelClaimRequest claimModel
    ) {
        PreAuthorizationRequest preAuth = built.primaryPreAuthorization();

        String preAuthRefs = claimModel.preAuthRefNo() == null
                ? null
                : String.join(",", claimModel.preAuthRefNo());

        ClaimRequest claimRequest = ClaimRequest.builder
































                        ()
                .patientId(invoice.getPatientId())
                .encounterId(invoice.getEncounterId())
                .financialDocumentId(invoice.getId())
                .preAuthorizationId(preAuth == null ? null : preAuth.getId())
                .patientInsuranceId(preAuth == null ? null : preAuth.getPatientInsuranceId())
                .claimType(built.claimType())
                .claimSubType(built.claimSubType())
                .uploadName(uploadName)
                .provClaimNo(built.provClaimNo())
                .claimReference(invoice.getClaimReference())
                .preAuthRefNo(preAuthRefs)
                .approvalResponseId(preAuth == null ? null : preAuth.getApprovalResponseId())
                .totalNet(claimModel.totalNet())
                .status(ClaimStatus.SUBMITTING)
                .requestJson(requestJson)
                .build();

        claimRequest = claimRequestRepository.save(claimRequest);
        claimSettlementMembershipService.bindNewClaim(claimRequest);

        List<ClaimItem> items = new ArrayList<>();
        List<WaseelApprovalItem> waseelItems = claimModel.items() == null
                ? List.of()
                : claimModel.items();

        for (int i = 0; i < waseelItems.size(); i++) {
            WaseelApprovalItem waseelItem = waseelItems.get(i);
            FinancialDocumentItem invoiceItem =
                    i < built.invoiceItems().size() ? built.invoiceItems().get(i) : null;

            items.add(ClaimItem.builder()
                    .claimRequestId(claimRequest.getId())
                    .sequence(waseelItem.sequence() == null ? i + 1 : waseelItem.sequence())
                    .patientServiceProductId(
                            invoiceItem == null ? null : invoiceItem.getPatientServiceProductId()
                    )
                    .financialDocumentItemId(invoiceItem == null ? null : invoiceItem.getId())
                    .billingChargeLineId(
                            invoiceItem == null ? null : invoiceItem.getBillingChargeLineId()
                    )
                    .itemType(waseelItem.type())
                    .itemCode(waseelItem.itemCode())
                    .itemDescription(waseelItem.itemDescription())
                    .invoiceNo(waseelItem.invoiceNo())
                    .quantity(waseelItem.quantity() == null
                            ? null
                            : BigDecimal.valueOf(waseelItem.quantity()))
                    .unitPrice(waseelItem.unitPrice())
                    .net(waseelItem.net())
                    .patientShare(waseelItem.patientShare())
                    .payerShare(waseelItem.payerShare())
                    .build());
        }

        claimItemRepository.saveAll(items);

        log.info(
                "[CLAIM_SUBMIT] Persisted draft claimId={} encounterId={} invoiceId={} items={}",
                claimRequest.getId(),
                invoice.getEncounterId(),
                invoice.getId(),
                items.size()
        );

        return claimRequest;
    }

    private String ensureUniqueUploadName(String preferred) {
        String name = preferred == null || preferred.isBlank()
                ? "CLM-" + Instant.now().toEpochMilli()
                : preferred.trim();

        for (int attempt = 0; attempt < 5; attempt++) {
            List<Long> existing = waseelClaimService.checkExtractionName(name);
            if (existing == null || existing.isEmpty()) {
                return name;
            }
            name = preferred + "-" + Instant.now().toEpochMilli() + "-" + attempt;
        }
        return name;
    }

    private ClaimRequest markFailed(ClaimRequest claimRequest, String requestJson, String details) {
        claimRequest.setStatus(ClaimStatus.FAILED);
        claimRequest.setRequestJson(requestJson);
        claimRequest.setMessage(details);
        log.error("[CLAIM_SUBMIT] Claim upload failed claimId={} details={}", claimRequest.getId(), details);
        claimSettlementNumberService.applyOutcome(claimRequest);
        ClaimRequest failed = claimRequestRepository.save(claimRequest);
        patientActivityService.recordClaimStatus(failed);
        return failed;
    }

    private String resolveOutcome(WaseelClaimUploadResponse response) {
        if (response == null) {
            return null;
        }
        if (response.noOfAcceptedClaims() != null && response.noOfAcceptedClaims() > 0) {
            return "ACCEPTED";
        }
        if (response.noOfUploadedClaims() != null && response.noOfUploadedClaims() > 0) {
            return "UPLOADED";
        }
        return "SUBMITTED";
    }

    private String buildWaseelFailureMessage(int statusCode, String responseBody, String fallback) {
        String body = responseBody == null || responseBody.isBlank() ? fallback : responseBody;
        return "Waseel claim upload failed (HTTP " + statusCode + "): " + body;
    }

    private void applyUploadOutcome(
            ClaimRequest claimRequest,
            WaseelClaimUploadResponse response,
            String responseJson
    ) {
        claimRequest.setUploadId(response == null ? claimRequest.getUploadId() : response.uploadId());
        claimRequest.setUploadName(response == null ? claimRequest.getUploadName() : response.uploadName());
        claimRequest.setResponseJson(responseJson);
        claimRequest.setMessage(response == null ? null : response.message());

        claimStatusRefreshService.applySummaryStatus(claimRequest, response);

        if (claimRequest.getStatus() == null || claimRequest.getStatus() == ClaimStatus.SUBMITTING) {
            claimRequest.setStatus(ClaimStatus.SUBMITTED);
            claimRequest.setOutcome(resolveOutcome(response));
        }
    }

    private String batchOutcome(List<ClaimRequest> claims) {
        long accepted = countStatus(claims, ClaimStatus.ACCEPTED);
        long rejected = countStatus(claims, ClaimStatus.REJECTED) + countStatus(claims, ClaimStatus.FAILED);
        if (accepted > 0 && rejected > 0) {
            return "PARTIAL";
        }
        if (accepted == claims.size()) {
            return "ACCEPTED";
        }
        ClaimRequest first = claims.get(0);
        return first.getOutcome();
    }

    private String batchMessage(List<ClaimRequest> claims) {
        long accepted = countStatus(claims, ClaimStatus.ACCEPTED);
        long rejected = countStatus(claims, ClaimStatus.REJECTED) + countStatus(claims, ClaimStatus.FAILED);
        if (accepted > 0 && rejected > 0) {
            return "Waseel accepted " + accepted + " claim(s) and rejected " + rejected + " claim(s).";
        }
        return claims.get(0).getMessage();
    }

    private long countStatus(List<ClaimRequest> claims, ClaimStatus status) {
        return claims.stream().filter(claim -> claim.getStatus() == status).count();
    }

    private String buildValidationFailureMessage(List<ClaimValidationError> validationErrors) {
        if (validationErrors == null || validationErrors.isEmpty()) {
            return "Claim validation failed before Waseel upload.";
        }
        ClaimValidationError first = validationErrors.get(0);
        if (validationErrors.size() == 1) {
            return first.message();
        }
        return first.message() + " (" + validationErrors.size() + " validation issue(s) found).";
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize claim payload", ex);
        }
    }

    /** Drops invoices already held by an active statement of this claim type; other claim types still list them. */
    private List<FinancialDocument> excludeActivelyGrouped(List<FinancialDocument> invoices, WaseelClaimType claimType) {
        if (invoices == null || invoices.isEmpty()) {
            return List.of();
        }
        Set<Long> grouped = claimSettlementMembershipService.activeDocumentIds(
                invoices.stream().map(FinancialDocument::getId).filter(Objects::nonNull).toList(),
                claimType
        );
        if (grouped.isEmpty()) {
            return invoices;
        }
        return invoices.stream()
                .filter(invoice -> invoice.getId() == null || !grouped.contains(invoice.getId()))
                .toList();
    }

    private Map<Long, ClaimRequest> latestClaimByInvoice(List<Long> invoiceIds, WaseelClaimType claimType) {
        Map<Long, ClaimRequest> latest = new LinkedHashMap<>();
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            return latest;
        }
        for (ClaimRequest claim : claimRequestRepository.findByFinancialDocumentIdIn(invoiceIds)) {
            if (claim.getFinancialDocumentId() == null || claim.getId() == null || claim.getClaimType() != claimType) {
                continue;
            }
            ClaimRequest current = latest.get(claim.getFinancialDocumentId());
            if (current == null || claim.getId() > current.getId()) {
                latest.put(claim.getFinancialDocumentId(), claim);
            }
        }
        return latest;
    }

    private PendingClaimHistory claimHistory(ClaimRequest claim) {
        return claim == null
                ? PendingClaimHistory.NEW
                : PendingClaimHistory.of(claim.getStatus(), claim.getSubmittedAt() != null);
    }

    private String claimHistoryMessage(ClaimRequest claim) {
        if (claimHistory(claim) == PendingClaimHistory.NEW || claim.getMessage() == null || claim.getMessage().isBlank()) {
            return null;
        }
        return claim.getMessage().trim();
    }
}