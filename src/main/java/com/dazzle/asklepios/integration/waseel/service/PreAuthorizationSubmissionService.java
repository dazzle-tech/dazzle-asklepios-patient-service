package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.PreAuthorizationCareTeam;
import com.dazzle.asklepios.domain.PreAuthorizationDiagnosis;
import com.dazzle.asklepios.domain.PreAuthorizationItem;
import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.PreAuthorizationSupportingInfo;
import com.dazzle.asklepios.domain.PreAuthorizationTrack;
import com.dazzle.asklepios.domain.enumeration.PatientActivityType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import com.dazzle.asklepios.service.CoverageApprovalRoutingService;
import com.dazzle.asklepios.service.PatientActivityService;
import com.dazzle.asklepios.service.eligibility.EligibilityContractRules;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.integration.waseel.config.WaseelApiProperties;
import com.dazzle.asklepios.integration.waseel.event.PreAuthorizationApprovedEvent;
import com.dazzle.asklepios.integration.waseel.event.PreAuthorizationDecisionCommittedEvent;
import com.dazzle.asklepios.integration.waseel.dto.approval.ApprovalResponse;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalCareTeam;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalDiagnosis;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalEligibilitySnapshot;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalItem;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalRequest;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalSupportingInfo;
import com.dazzle.asklepios.integration.waseel.service.readiness.PreAuthorizationReadinessService;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.repository.PreAuthorizationCareTeamRepository;
import com.dazzle.asklepios.repository.PreAuthorizationDiagnosisRepository;
import com.dazzle.asklepios.repository.PreAuthorizationItemRepository;
import com.dazzle.asklepios.repository.PreAuthorizationRequestRepository;
import com.dazzle.asklepios.repository.PreAuthorizationSupportingInfoRepository;
import com.dazzle.asklepios.repository.PreAuthorizationTrackRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class PreAuthorizationSubmissionService {

    private final ApprovalRequestBuilderService approvalRequestBuilderService;
    private final ApprovalEligibilitySnapshotService snapshotService;
    private final WaseelApprovalService waseelApprovalService;
    private final EligibilityRequestResolverService eligibilityRequestResolverService;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final PreAuthorizationReadinessService preAuthorizationReadinessService;

    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;

    private final PreAuthorizationRequestRepository preAuthorizationRequestRepository;
    private final PreAuthorizationItemRepository preAuthorizationItemRepository;
    private final PreAuthorizationDiagnosisRepository preAuthorizationDiagnosisRepository;
    private final PreAuthorizationCareTeamRepository preAuthorizationCareTeamRepository;
    private final PreAuthorizationSupportingInfoRepository preAuthorizationSupportingInfoRepository;
    private final PreAuthorizationTrackRepository preAuthorizationTrackRepository;

    private final WaseelApiProperties waseelApiProperties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final PatientActivityService patientActivityService;
    private final CoverageApprovalRoutingService coverageApprovalRoutingService;

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class
    )
    public ApprovalResponse submitIfRequired(Long encounterId) {
        return submitIfRequiredInternal(encounterId);
    }

    /**
     * Submits pending pre-authorization items within the caller's transaction.
     * Used when ordering items that must not persist if Waseel submission fails.
     */
    @Transactional(
            propagation = Propagation.REQUIRED,
            rollbackFor = Exception.class
    )
    public ApprovalResponse submitIfRequiredJoiningTransaction(Long encounterId) {
        return submitIfRequiredInternal(encounterId);
    }

    private ApprovalResponse submitIfRequiredInternal(Long encounterId) {
        if (!encounterInsuranceEligibilityService.isInsuranceEncounter(encounterId)) {
            log.debug(
                    "Skipping pre-authorization submission for encounterId={} — not an insurance encounter",
                    encounterId
            );
            return null;
        }

        PatientEncounter encounter = patientEncounterRepository.findById(encounterId)
                .orElseThrow(() -> new BadRequestAlertException(
                        "Encounter not found",
                        "preAuthorization",
                        "encounter.notFound"
                ));

        Long eligibilityRequestId =
                eligibilityRequestResolverService.resolveLatestSuccessfulEligibilityId(encounter);

        return executeSubmitIfRequired(eligibilityRequestId, encounterId);
    }

    private List<PatientServiceAndProduct> loadUnsubmittedPendingItems(Long encounterId) {
        return patientServiceAndProductRepository
                .findByEncounterIdAndPreAuthorizationStatusAndPreAuthorizationRequestIdIsNull(
                        encounterId,
                        PreAuthorizationStatus.PENDING_APPROVAL
                )
                .stream()
                .filter(PreAuthorizationSubmissionService::waitsForWaseel)
                .toList();
    }

    /**
     * Coverage contract visits sent to Waseel (HYBRID, WASEEL): a dental treatment going to Waseel takes
     * the visit's default services (consultation, fees) into the same request, as the Waseel eligibility
     * contract does. A default service not posted yet waits off the account; one already posted (even
     * reserved or paid) keeps its posting and only waits for the decision, which then refreshes its
     * shares (a rejected line moves to the patient). Waseel-only visits are unchanged.
     */
    private List<PatientServiceAndProduct> withVisitDefaultServices(
            Long encounterId,
            List<PatientServiceAndProduct> pendingItems
    ) {
        boolean sendsDentalTreatment = pendingItems.stream().anyMatch(EligibilityContractRules::isDentalTreatment);
        if (!sendsDentalTreatment || !coverageApprovalRoutingService.encounterHasWaseelCoverageContract(encounterId)) {
            return pendingItems;
        }

        Long insuranceId = pendingItems.stream()
                .filter(EligibilityContractRules::isDentalTreatment)
                .map(PatientServiceAndProduct::getPatientInsuranceId)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        List<PatientServiceAndProduct> defaultServices = patientServiceAndProductRepository.findByEncounterId(encounterId)
                .stream()
                .filter(line -> joinsDentalRequest(line, insuranceId))
                .toList();
        if (defaultServices.isEmpty()) {
            return pendingItems;
        }

        defaultServices.forEach(line -> {
            line.setPreAuthorizationStatus(PreAuthorizationStatus.PENDING_APPROVAL);
            line.setPreAuthorizationRequired(true);
            if (!Boolean.TRUE.equals(line.getIsBilled())) {
                line.setPaymentStatus(PaymentStatus.SKIPPED_PENDING_PRE_AUTH);
            }
        });
        patientServiceAndProductRepository.saveAll(defaultServices);
        log.info(
                "[PREAUTH_SUBMIT] Default services join the dental pre-authorization. encounterId={} pspIds={}",
                encounterId,
                defaultServices.stream().map(PatientServiceAndProduct::getId).toList()
        );

        List<PatientServiceAndProduct> withDefaults = new ArrayList<>(pendingItems);
        withDefaults.addAll(defaultServices);
        return withDefaults;
    }

    /** A default service of the visit, under the same insurance, not sent or decided yet. */
    private static boolean joinsDentalRequest(PatientServiceAndProduct line, Long insuranceId) {
        if (!EligibilityContractRules.isDefaultService(line)
                || insuranceId == null
                || !insuranceId.equals(line.getPatientInsuranceId())
                || line.getPaymentStatus() == PaymentStatus.CANCELLED
                || line.isUncoveredCashItem()
                || Boolean.TRUE.equals(line.getIsExempted())
                || line.getPreAuthorizationRequestId() != null) {
            return false;
        }
        PreAuthorizationStatus status = line.getPreAuthorizationStatus();
        return status == null || status == PreAuthorizationStatus.NOT_REQUIRED;
    }

    /**
     * A line held off the account, or a posted line the coverage contract sent for approval after
     * it was billed (it keeps its posting; the decision refreshes its shares).
     */
    static boolean waitsForWaseel(PatientServiceAndProduct item) {
        if (item.getPaymentStatus() == PaymentStatus.CANCELLED) {
            return false;
        }
        return Boolean.FALSE.equals(item.getIsBilled())
                || Boolean.TRUE.equals(item.getPreAuthorizationRequired());
    }

    private ApprovalResponse executeSubmitIfRequired(Long eligibilityRequestId, Long encounterId) {
        List<PatientServiceAndProduct> pendingItems =
                withVisitDefaultServices(encounterId, loadUnsubmittedPendingItems(encounterId));

        if (pendingItems.isEmpty()) {
            log.info(
                    "[PREAUTH_SUBMIT] No unsubmitted PENDING_APPROVAL items for encounterId={} — skipping Waseel submission",
                    encounterId
            );
            return null;
        }

        log.info(
                "[PREAUTH_SUBMIT] Submitting pre-authorization to Waseel. encounterId={} pendingItemCount={}",
                encounterId,
                pendingItems.size()
        );

        PatientEncounter encounter = patientEncounterRepository.findById(encounterId)
                .orElseThrow(() -> new BadRequestAlertException(
                        "Encounter not found",
                        "preAuthorization",
                        "encounter.notFound"
                ));

        // Every field Waseel makes mandatory for the claim type must be filled; the lines stay held until then.
        preAuthorizationReadinessService.requireReady(encounter, pendingItems);

        WaseelApprovalRequest request =
                approvalRequestBuilderService.buildRequest(
                        eligibilityRequestId,
                        encounterId,
                        pendingItems
                );

        WaseelApprovalEligibilitySnapshot snapshot =
                snapshotService.buildSnapshot(eligibilityRequestId);

        validateSnapshot(snapshot);

        String requestJson = toJson(request);

        PreAuthorizationRequest preAuthorization =
                savePreAuthorizationRequest(
                        encounter,
                        request,
                        snapshot,
                        requestJson
                );

        saveDetails(preAuthorization, request, pendingItems);

        try {
            logPreAuthorizationRequest(request, requestJson);

            ApprovalResponse response = waseelApprovalService.requestApproval(request);
            String responseJson = toJson(response);

            updatePreAuthorizationSuccess(preAuthorization, response, responseJson);
            saveTrack(preAuthorization, "SUBMIT", requestJson, responseJson, response);
            updateItemsAfterResponse(pendingItems, preAuthorization, response);
            recordPreAuthorizationActivities(encounter, preAuthorization, response);

            return response;

        } catch (HttpStatusCodeException ex) {
            String waseelBody = ex.getResponseBodyAsString();
            String details = buildWaseelFailureMessage(ex.getStatusCode().value(), waseelBody, ex.getMessage());

            updatePreAuthorizationFailure(preAuthorization, details);
            linkItemsToFailedRequest(pendingItems, preAuthorization);
            saveTrackFailure(preAuthorization, "SUBMIT", requestJson, details);

            throw new BadRequestAlertException(
                    details,
                    "preAuthorization",
                    "waseel.submit.failed"
            );
        } catch (RestClientException ex) {
            String details = "Failed to submit pre-authorization to Waseel: " + ex.getMessage();

            updatePreAuthorizationFailure(preAuthorization, details);
            linkItemsToFailedRequest(pendingItems, preAuthorization);
            saveTrackFailure(preAuthorization, "SUBMIT", requestJson, details);

            throw new BadRequestAlertException(
                    details,
                    "preAuthorization",
                    "waseel.submit.failed"
            );
        }
    }

    private String buildWaseelFailureMessage(int statusCode, String responseBody, String fallback) {
        String body = responseBody == null ? "" : responseBody.trim();
        if (!body.isEmpty() && body.length() > 500) {
            body = body.substring(0, 500) + "...";
        }

        if (!body.isEmpty()) {
            return "Waseel rejected pre-authorization (HTTP " + statusCode + "): " + body;
        }

        return "Failed to submit pre-authorization to Waseel (HTTP "
                + statusCode
                + "): "
                + (fallback == null ? "unknown error" : fallback);
    }

    private void logPreAuthorizationRequest(
            WaseelApprovalRequest request,
            String requestJson
    ) {
        log.info("============== PRE AUTH CARE TEAM ==============");

        if (request.careTeam() != null && !request.careTeam().isEmpty()) {
            request.careTeam().forEach(careTeam -> {
                log.info("practitionerName={}", careTeam.practitionerName());
                log.info("physicianCode={}", careTeam.physicianCode());
                log.info("practitionerRole={}", careTeam.practitionerRole());
                log.info("careTeamRole={}", careTeam.careTeamRole());
                log.info("speciality={}", careTeam.speciality());
                log.info("specialityCode={}", careTeam.specialityCode());
                log.info("qualificationCode={}", careTeam.qualificationCode());
            });
        } else {
            log.info("careTeam is empty");
        }

        log.info("============== PRE AUTH ITEMS ==============");

        if (request.items() != null && !request.items().isEmpty()) {
            request.items().forEach(item -> {
                log.info("sequence={}", item.sequence());
                log.info("type={}", item.type());
                log.info("itemCode={}", item.itemCode());
                log.info("itemDescription={}", item.itemDescription());
                log.info("quantity={}", item.quantity());
                log.info("unitPrice={}", item.unitPrice());
                log.info("net={}", item.net());
                log.info("patientShare={}", item.patientShare());
                log.info("payerShare={}", item.payerShare());
                log.info("careTeamSequence={}", item.careTeamSequence());
                log.info("diagnosisSequence={}", item.diagnosisSequence());
            });
        } else {
            log.info("items is empty");
        }

        System.out.println("WASEEL REQUEST JSON for PRE-AUth = " + requestJson);
        log.info("============== REQUEST JSON ==============");
        log.info(requestJson);
        log.info("=========================================");
    }

    private void validateSnapshot(WaseelApprovalEligibilitySnapshot snapshot) {
        if (snapshot == null) {
            throw new BadRequestAlertException(
                    "Eligibility snapshot not found",
                    "preAuthorization",
                    "eligibility.snapshotNotFound"
            );
        }

        if (snapshot.patientInsuranceId() == null) {
            throw new BadRequestAlertException(
                    "Patient insurance not found in eligibility",
                    "preAuthorization",
                    "patientInsurance.notFound"
            );
        }
    }

    private PreAuthorizationRequest savePreAuthorizationRequest(
            PatientEncounter encounter,
            WaseelApprovalRequest request,
            WaseelApprovalEligibilitySnapshot snapshot,
            String requestJson
    ) {
        PreAuthorizationRequest preAuthorization = PreAuthorizationRequest.builder()
                .patientId(encounter.getPatient().getId())
                .encounterId(encounter.getId())
                .patientInsuranceId(snapshot.patientInsuranceId())
                .providerId(firstNonBlank(snapshot.providerId(), waseelApiProperties.providerId()))
                .providerNphiesId(firstNonBlank(waseelApiProperties.nphiesId(), snapshot.providerId()))
                .eligibilityResponseId(firstNonBlank(
                        snapshot.eligibilityResponseId(),
                        request.preAuthorizationInfo().eligibilityResponseId()))
                .eligibilityResponseUrl(firstNonBlank(
                        snapshot.eligibilityResponseUrl(),
                        request.preAuthorizationInfo().eligibilityResponseUrl()))
                .eligibilityOfflineId(request.preAuthorizationInfo().eligibilityOfflineId())
                .eligibilityOfflineDate(request.preAuthorizationInfo().eligibilityOfflineDate())
                .dateOrdered(request.preAuthorizationInfo().dateOrdered())
                .payeeId(request.preAuthorizationInfo().payeeId())                .payeeType(request.preAuthorizationInfo().payeeType())
                .preauthType(request.preAuthorizationInfo().type())
                .preauthSubType(request.preAuthorizationInfo().subType())
                .episodeId(request.preAuthorizationInfo().episodeId())
                .prescription(request.preAuthorizationInfo().prescription())
                .transfer(Boolean.TRUE.equals(request.transfer()))
                .isNewBorn(Boolean.TRUE.equals(request.isNewBorn()))
                .isCancelled(Boolean.FALSE)
                .destinationId(firstNonBlank(snapshot.destinationId(), request.destinationId()))
                .encounterStatus(request.encounter() == null ? null : request.encounter().status())
                .encounterClass(request.encounter() == null ? null : request.encounter().encounterClass())
                .serviceType(request.encounter() == null ? null : request.encounter().serviceType())
                .serviceEventType(request.encounter() == null ? null : request.encounter().serviceEventType())
                .serviceProvider(request.encounter() == null ? null : request.encounter().serviceProvider())
                .encounterStartDate(request.encounter() == null ? null : request.encounter().startDate())
                .encounterEndDate(request.encounter() == null ? null : request.encounter().periodEnd())
                .totalNet(request.totalNet() == null ? BigDecimal.ZERO : request.totalNet())
                .status("SUBMITTING")
                .requestJson(requestJson)
                .build();

        return preAuthorizationRequestRepository.saveAndFlush(preAuthorization);
    }

    private void saveDetails(
            PreAuthorizationRequest preAuthorization,
            WaseelApprovalRequest request,
            List<PatientServiceAndProduct> sourceItems
    ) {
        saveSupportingInfo(preAuthorization, request.supportingInfo());
        saveDiagnosis(preAuthorization, request.diagnosis());
        saveCareTeam(preAuthorization, request.careTeam());
        saveItems(preAuthorization, request.items(), sourceItems);
    }

    private void saveSupportingInfo(
            PreAuthorizationRequest preAuthorization,
            List<WaseelApprovalSupportingInfo> supportingInfo
    ) {
        if (supportingInfo == null || supportingInfo.isEmpty()) {
            return;
        }

        List<PreAuthorizationSupportingInfo> entities = supportingInfo.stream()
                .map(info -> PreAuthorizationSupportingInfo.builder()
                        .preAuthorization(preAuthorization)
                        .sequence(info.sequence())
                        .category(info.category())
                        .code(info.code())
                        .fromDate(parseDate(info.fromDate()))
                        .toDate(parseDate(info.toDate()))
                        .value(info.value())
                        .reason(info.reason())
                        .attachment(info.attachment())
                        .attachmentName(info.attachmentName())
                        .attachmentType(info.attachmentType())
                        .unit(info.unit())
                        .attachmentDate(parseDate(info.attachmentDate()))
                        .build())
                .toList();

        preAuthorizationSupportingInfoRepository.saveAll(entities);
    }

    private void saveDiagnosis(
            PreAuthorizationRequest preAuthorization,
            List<WaseelApprovalDiagnosis> diagnosis
    ) {
        if (diagnosis == null || diagnosis.isEmpty()) {
            return;
        }

        List<PreAuthorizationDiagnosis> entities = diagnosis.stream()
                .map(d -> PreAuthorizationDiagnosis.builder()
                        .preAuthorization(preAuthorization)
                        .sequence(d.sequence())
                        .diagnosisCode(d.diagnosisCode())
                        .diagnosisDescription(d.diagnosisDescription())
                        .diagnosisType(d.type())
                        .onAdmission(null)
                        .build())
                .toList();

        preAuthorizationDiagnosisRepository.saveAll(entities);
    }

    private void saveCareTeam(
            PreAuthorizationRequest preAuthorization,
            List<WaseelApprovalCareTeam> careTeam
    ) {
        if (careTeam == null || careTeam.isEmpty()) {
            return;
        }

        List<PreAuthorizationCareTeam> entities = careTeam.stream()
                .map(c -> PreAuthorizationCareTeam.builder()
                        .preAuthorization(preAuthorization)
                        .sequence(c.sequence())
                        .practitionerName(c.practitionerName())
                        .physicianCode(c.physicianCode())
                        .practitionerRole(c.practitionerRole())
                        .careTeamRole(c.careTeamRole())
                        .speciality(c.speciality())
                        .specialityCode(c.specialityCode())
                        .qualificationCode(c.qualificationCode())
                        .build())
                .toList();

        preAuthorizationCareTeamRepository.saveAll(entities);
    }

    private void saveItems(
            PreAuthorizationRequest preAuthorization,
            List<WaseelApprovalItem> items,
            List<PatientServiceAndProduct> sourceItems
    ) {
        if (items == null || items.isEmpty()) {
            return;
        }

        List<PatientServiceAndProduct> filteredSourceItems = sourceItems == null
                ? List.of()
                : sourceItems.stream()
                .filter(item -> Boolean.FALSE.equals(item.getIsBilled()))
                .toList();

        List<PreAuthorizationItem> entities = items.stream()
                .map(item -> {
                    PatientServiceAndProduct source = findSourceItem(item.sequence(), filteredSourceItems);

                    return PreAuthorizationItem.builder()
                            .preAuthorizationId(preAuthorization.getId())
                            .sequence(item.sequence())
                            .itemType(item.type())
                            .itemCode(item.itemCode())
                            .itemDescription(item.itemDescription())
                            .nonStandardCode(item.nonStandardCode())
                            .nonStandardDesc(item.nonStandardDesc())
                            .isPackage(Boolean.TRUE.equals(item.isPackage()))
                            .isMaternity(Boolean.TRUE.equals(item.isMaternity()))
                            .bodySite(item.bodySite())
                            .subSite(item.subSite())
                            .quantity(
                                    item.quantity() == null
                                            ? BigDecimal.ZERO
                                            : BigDecimal.valueOf(item.quantity())
                            )
                            .quantityCode(item.quantityCode())
                            .unitPrice(item.unitPrice())
                            .discount(item.discount())
                            .factor(item.factor())
                            .taxPercent(item.taxPercent())
                            .tax(item.tax())
                            .patientSharePercent(item.patientSharePercent())
                            .patientShare(item.patientShare())
                            .payerShare(item.payerShare())
                            .net(item.net())
                            .startDate(item.startDate())
                            .endDate(item.endDate())
                            .invoiceNo(item.invoiceNo())
                            .brandMedicationId(source == null ? null : source.getBrandMedicationId())
                            .diagnosticTestId(source == null ? null : source.getDiagnosticTestId())
                            .serviceId(source == null ? null : source.getServiceId())
                            .procedureId(source == null ? null : source.getProcedureId())
                            .rawJson(toJson(item))
                            .build();
                })
                .toList();

        preAuthorizationItemRepository.saveAll(entities);
    }

    private PatientServiceAndProduct findSourceItem(
            Integer sequence,
            List<PatientServiceAndProduct> sourceItems
    ) {
        if (sequence == null || sourceItems == null || sourceItems.isEmpty()) {
            return null;
        }

        int index = sequence - 1;

        if (index >= 0 && index < sourceItems.size()) {
            return sourceItems.get(index);
        }

        return null;
    }

    private void recordPreAuthorizationActivities(
            PatientEncounter encounter,
            PreAuthorizationRequest preAuthorization,
            ApprovalResponse response
    ) {
        if (encounter == null || encounter.getPatient() == null || preAuthorization.getId() == null) {
            return;
        }

        Long appointmentId = encounter.getAppointment() == null ? null : encounter.getAppointment().getId();
        patientActivityService.recordOccurred(
                encounter.getPatient().getId(),
                encounter.getId(),
                appointmentId,
                PatientActivityType.PRIOR_AUTHORIZATION_REQUEST,
                PatientActivityService.SOURCE_PRE_AUTHORIZATION,
                preAuthorization.getId(),
                "Prior authorization requested"
        );

        PreAuthorizationStatus status = mapResponseStatus(response);
        if (status == PreAuthorizationStatus.PENDING_APPROVAL || status == PreAuthorizationStatus.REJECTED) {
            patientActivityService.recordOccurred(
                    encounter.getPatient().getId(),
                    encounter.getId(),
                    appointmentId,
                    PatientActivityType.AUTHORIZATION_FOLLOW_UP,
                    PatientActivityService.SOURCE_PRE_AUTHORIZATION,
                    preAuthorization.getId(),
                    "Authorization follow-up"
            );
        }
    }

    private void updatePreAuthorizationSuccess(
            PreAuthorizationRequest preAuthorization,
            ApprovalResponse response,
            String responseJson
    ) {
        preAuthorization.setStatus(safe(response == null ? null : response.status(), "SUBMITTED"));
        preAuthorization.setOutcome(response == null ? null : response.outcome());
        preAuthorization.setDisposition(response == null ? null : response.disposition());
        preAuthorization.setMessage(response == null ? null : response.disposition());
        preAuthorization.setTransactionId(response == null ? null : response.transactionId());
        preAuthorization.setOutgoingTransactionId(response == null ? null : response.outgoingTransactionId());
        preAuthorization.setApprovalRequestId(
                response == null ? null : response.approvalRequestId());

        preAuthorization.setApprovalResponseId(
                response == null ? null : response.approvalResponseId());

        preAuthorization.setPreAuthRefNo(
                response == null ? null : response.preAuthRefNo());
        preAuthorization.setResponseJson(responseJson);

        preAuthorizationRequestRepository.saveAndFlush(preAuthorization);
    }

    private void updatePreAuthorizationFailure(
            PreAuthorizationRequest preAuthorization,
            String message
    ) {
        preAuthorization.setStatus("FAILED");
        preAuthorization.setMessage(message);
        preAuthorizationRequestRepository.saveAndFlush(preAuthorization);
    }

    private void linkItemsToFailedRequest(
            List<PatientServiceAndProduct> pendingItems,
            PreAuthorizationRequest preAuthorization
    ) {
        if (pendingItems == null || pendingItems.isEmpty() || preAuthorization == null) {
            return;
        }

        for (PatientServiceAndProduct item : pendingItems) {
            item.setPreAuthorizationRequestId(preAuthorization.getId());
            item.setPreAuthorizationStatus(PreAuthorizationStatus.PENDING_APPROVAL);
        }

        patientServiceAndProductRepository.saveAll(pendingItems);
    }

    private void saveTrack(
            PreAuthorizationRequest preAuthorization,
            String trackType,
            String requestJson,
            String responseJson,
            ApprovalResponse response
    ) {
        PreAuthorizationTrack track = PreAuthorizationTrack.builder()
                .preAuthorization(preAuthorization)
                .trackType(trackType)
                .status(response == null ? null : response.status())
                .outcome(response == null ? null : response.outcome())
                .message(response == null ? null : response.disposition())
                .disposition(response == null ? null : response.disposition())
                .transactionId(response == null ? null : response.transactionId())
                .outgoingTransactionId(response == null ? null : response.outgoingTransactionId())
                .approvalRequestId(response == null ? null : response.approvalRequestId())
                .approvalResponseId(response == null ? null : response.approvalResponseId())                .requestJson(requestJson)
                .responseJson(responseJson)
                .build();

        preAuthorizationTrackRepository.save(track);
    }

    private void saveTrackFailure(
            PreAuthorizationRequest preAuthorization,
            String trackType,
            String requestJson,
            String message
    ) {
        PreAuthorizationTrack track = PreAuthorizationTrack.builder()
                .preAuthorization(preAuthorization)
                .trackType(trackType)
                .status("FAILED")
                .message(message)
                .requestJson(requestJson)
                .build();

        preAuthorizationTrackRepository.save(track);
    }

    private void updateItemsAfterResponse(
            List<PatientServiceAndProduct> pendingItems,
            PreAuthorizationRequest preAuthorization,
            ApprovalResponse response
    ) {
        PreAuthorizationStatus status = mapResponseStatus(response);

        for (PatientServiceAndProduct item : pendingItems) {
            item.setPreAuthorizationStatus(status);
            item.setPreAuthorizationRequestId(preAuthorization.getId());
            item.setPreAuthorizationReferenceNo(preAuthorization.getPreAuthRefNo());

            if (status == PreAuthorizationStatus.APPROVED) {
                item.setPreAuthorizationRequired(false);
                item.setPaymentStatus(PaymentStatus.PENDING);
            }

            // Same as a rejection read by a refresh: the patient pays as cash or cancels.
            if (status == PreAuthorizationStatus.REJECTED) {
                item.setPreAuthorizationRequired(false);
                if (!Boolean.TRUE.equals(item.getIsBilled())) {
                    item.setPaymentStatus(PaymentStatus.PENDING);
                }
            }
        }

        patientServiceAndProductRepository.saveAll(pendingItems);

        if (status == PreAuthorizationStatus.APPROVED && !pendingItems.isEmpty()) {
            List<Long> approvedItemIds =
                    pendingItems.stream()
                            .map(PatientServiceAndProduct::getId)
                            .filter(Objects::nonNull)
                            .toList();

            applicationEventPublisher.publishEvent(
                    new PreAuthorizationApprovedEvent(
                            pendingItems.get(0).getEncounterId(),
                            approvedItemIds
                    )
            );
        }

        if (status == PreAuthorizationStatus.REJECTED && !pendingItems.isEmpty()) {
            applicationEventPublisher.publishEvent(
                    new PreAuthorizationDecisionCommittedEvent(pendingItems.get(0).getEncounterId())
            );
        }
    }

    private PreAuthorizationStatus mapResponseStatus(ApprovalResponse response) {
        if (response == null) {
            return PreAuthorizationStatus.PENDING_APPROVAL;
        }

        return PreAuthorizationWaseelStatusMapper.mapStatusAndOutcome(response.status(), response.outcome());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        return LocalDate.parse(value);
    }

    private Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }

        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }

        return "";
    }
}