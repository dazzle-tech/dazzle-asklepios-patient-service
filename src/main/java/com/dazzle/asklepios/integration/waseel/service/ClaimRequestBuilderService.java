package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimEncounterCopy;
import com.dazzle.asklepios.domain.BillingChargeLine;
import com.dazzle.asklepios.domain.BillingPayment;
import com.dazzle.asklepios.domain.BillingPricingSnapshot;
import com.dazzle.asklepios.domain.EmergencyTriage;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientRelation;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.PreAuthorizationRequest;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.ServiceSource;
import com.dazzle.asklepios.domain.enumeration.RelationType;
import com.dazzle.asklepios.domain.enumeration.billing.BillingPricingSnapshotStatus;
import com.dazzle.asklepios.domain.enumeration.billing.TaxType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import com.dazzle.asklepios.integration.waseel.config.WaseelApiProperties;
import com.dazzle.asklepios.integration.waseel.dto.approval.ApprovalEncounterMapper;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalDiagnosis;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalEligibilitySnapshot;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalItem;
import com.dazzle.asklepios.integration.waseel.dto.approval.WaseelApprovalSubscriber;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimEncounter;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimPreAuthorizationInfo;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelEmergencyEncounterMapper;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelEncounterEmergency;
import com.dazzle.asklepios.integration.waseel.service.LaboratoryItemSupportingInfoLinker.LabTestSource;
import com.dazzle.asklepios.integration.waseel.service.mapper.ApprovalCareTeamMapper;
import com.dazzle.asklepios.integration.waseel.service.mapper.ApprovalDiagnosisMapper;
import com.dazzle.asklepios.integration.waseel.service.mapper.ApprovalItemMapper;
import com.dazzle.asklepios.integration.waseel.service.mapper.ApprovalSubscriberMapper;
import com.dazzle.asklepios.integration.waseel.service.mapper.ApprovalSupportingInfoMapper;
import com.dazzle.asklepios.integration.waseel.service.mapper.DentalAttachmentSupportingInfoMapper;
import com.dazzle.asklepios.repository.ClaimEncounterCopyRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.ClaimEncounterDiagnosisRepository;
import com.dazzle.asklepios.repository.BillingChargeLineRepository;
import com.dazzle.asklepios.repository.BillingPaymentRepository;
import com.dazzle.asklepios.repository.BillingPricingSnapshotRepository;
import com.dazzle.asklepios.repository.EmergencyTriageRepository;
import com.dazzle.asklepios.repository.FinancialDocumentItemRepository;
import com.dazzle.asklepios.repository.PatientDiagnosisRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientRelationRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.repository.PreAuthorizationRequestRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds a Waseel claim request by reusing the Pre-Authorization mapping layer
 * and enriching with finalized invoice / billing / approved authorization data.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ClaimRequestBuilderService {

    private static final String PRE_AUTH_IDENTIFIER_URL =
            "http://nphies.sa/fhir/ksa/nphies-fs/StructureDefinition/extension-priorauth-response";

    private final ApprovalEligibilitySnapshotService snapshotService;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final EligibilityRequestResolverService eligibilityRequestResolverService;

    private final PatientEncounterRepository encounterRepository;
    private final ClaimRequestRepository claimRequestRepository;
    private final PatientDiagnosisRepository patientDiagnosisRepository;
    private final ClaimEncounterCopyRepository claimEncounterCopyRepository;
    private final ClaimEncounterDiagnosisRepository claimEncounterDiagnosisRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final PatientRelationRepository patientRelationRepository;
    private final FinancialDocumentItemRepository financialDocumentItemRepository;
    private final BillingChargeLineRepository billingChargeLineRepository;
    private final BillingPaymentRepository billingPaymentRepository;
    private final BillingPricingSnapshotRepository billingPricingSnapshotRepository;
    private final PreAuthorizationRequestRepository preAuthorizationRequestRepository;
    private final EmergencyTriageRepository emergencyTriageRepository;

    private final ApprovalEncounterMapper encounterMapper;
    private final ApprovalDiagnosisMapper approvalDiagnosisMapper;
    private final ApprovalCareTeamMapper approvalCareTeamMapper;
    private final ApprovalItemMapper approvalItemMapper;
    private final ApprovalSupportingInfoMapper approvalSupportingInfoMapper;
    private final DentalAttachmentSupportingInfoMapper dentalAttachmentSupportingInfoMapper;
    private final ApprovalSubscriberMapper approvalSubscriberMapper;

    private final WaseelApiProperties waseelApiProperties;
    private final WaseelClaimClassification waseelClaimClassification;
    private final com.dazzle.asklepios.service.FollowUpClaimPolicy followUpClaimPolicy;

    public record ClaimBuildResult(
            WaseelClaimRequest claimRequest,
            PreAuthorizationRequest primaryPreAuthorization,
            List<FinancialDocumentItem> invoiceItems,
            List<BillingChargeLine> chargeLines,
            List<BillingPayment> payments,
            String uploadName,
            String provClaimNo,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {}

    public ClaimBuildResult buildForInsuranceInvoice(FinancialDocument insuranceInvoice) {
        return buildForInsuranceInvoice(insuranceInvoice, WaseelClaimType.PROFESSIONAL, WaseelClaimSubType.OUTPATIENT);
    }

    public ClaimBuildResult buildForInsuranceInvoice(
            FinancialDocument insuranceInvoice,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {
        if (insuranceInvoice == null || insuranceInvoice.getId() == null) {
            throw new BadRequestAlertException(
                    "Insurance invoice is required for claim generation",
                    "claim",
                    "invoice.required"
            );
        }

        Long encounterId = insuranceInvoice.getEncounterId();
        encounterInsuranceEligibilityService.getValidatedInsuranceForPreAuthorization(encounterId);

        waseelClaimClassification.assertTypeAndSubType(claimType, claimSubType);

        PatientEncounter encounter = encounterRepository.findById(encounterId)
                .orElseThrow(() -> new BadRequestAlertException(
                        "Encounter not found",
                        "claim",
                        "encounter.notFound"
                ));

        waseelClaimClassification.assertEncounterMatches(
                encounter.getEncounterType(),
                claimType,
                claimSubType
        );

        Long eligibilityRequestId =
                eligibilityRequestResolverService.resolveLatestSuccessfulEligibilityId(encounter);

        WaseelApprovalEligibilitySnapshot snapshot =
                snapshotService.buildSnapshot(eligibilityRequestId);

        if (snapshot == null) {
            throw new BadRequestAlertException(
                    "Eligibility snapshot not found",
                    "claim",
                    "eligibility.snapshotNotFound"
            );
        }

        List<FinancialDocumentItem> allInvoiceItems =
                financialDocumentItemRepository.findByDocument_Id(insuranceInvoice.getId());

        if (allInvoiceItems == null || allInvoiceItems.isEmpty()) {
            throw new BadRequestAlertException(
                    "Insurance invoice has no line items for claim generation",
                    "claim",
                    "invoice.items.empty"
            );
        }

        List<PatientServiceAndProduct> allProducts = loadInvoiceProducts(allInvoiceItems);
        Map<Long, PatientServiceAndProduct> productById = allProducts.stream()
                .filter(p -> p.getId() != null)
                .collect(Collectors.toMap(
                        PatientServiceAndProduct::getId,
                        Function.identity(),
                        (a, b) -> a,
                        LinkedHashMap::new
                ));

        List<FinancialDocumentItem> invoiceItems = waseelClaimClassification.claimableItems(
                insuranceInvoice.getId(),
                allInvoiceItems,
                productById,
                claimType
        );

        if (invoiceItems.isEmpty()) {
            throw new BadRequestAlertException(
                    "Invoice has no " + claimType.name() + " items for this claim type",
                    "claim",
                    "invoice.items.type.empty"
            );
        }

        List<Long> chargeLineIds = invoiceItems.stream()
                .map(FinancialDocumentItem::getBillingChargeLineId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        List<BillingChargeLine> chargeLines = chargeLineIds.isEmpty()
                ? List.of()
                : billingChargeLineRepository.findAllById(chargeLineIds);

        Map<Long, BigDecimal> taxPercentByChargeLine = chargeLineIds.isEmpty()
                ? Map.of()
                : taxPercentByChargeLine(billingPricingSnapshotRepository
                        .findAllByChargeLine_IdInAndStatusOrderByIdDesc(
                                chargeLineIds,
                                BillingPricingSnapshotStatus.ACTIVE
                        ));

        List<BillingPayment> payments =
                billingPaymentRepository.findAllByEncounter_IdOrderByIdAsc(encounterId);

        List<PreAuthorizationRequest> preAuths =
                preAuthorizationRequestRepository.findByEncounterIdOrderByIdDesc(encounterId)
                        .stream()
                        .filter(p -> !Boolean.TRUE.equals(p.getIsCancelled()))
                        .filter(this::isUsablePreAuthorization)
                        .toList();

        PreAuthorizationRequest primaryPreAuth = selectPrimaryPreAuthorization(preAuths, claimType);

        String nphiesId = resolveNphiesId();
        String destinationId = resolveDestinationId(snapshot);

        WaseelApprovalSubscriber subscriber =
                Boolean.TRUE.equals(snapshot.isNewBorn())
                        ? buildSubscriber(encounter)
                        : null;

        List<WaseelApprovalDiagnosis> diagnoses = resolveClaimDiagnoses(encounterId);

        if (diagnoses.isEmpty()) {
            throw new BadRequestAlertException(
                    "Diagnosis is required before submitting a claim",
                    "claim",
                    "diagnosis.required"
            );
        }

        // Follow Up Setup: a follow up that must keep the first visit diagnosis
        followUpClaimPolicy.requireSameDiagnosis(encounter);

        Map<Integer, LabTestSource> labTestSources = new LinkedHashMap<>();
        var supportingInfo = ApprovalSupportingInfoMapper.withOnsetCode(
                dentalAttachmentSupportingInfoMapper.withDentalAttachments(
                        approvalSupportingInfoMapper.toClaimSupportingInfo(encounter, labTestSources),
                        encounter
                ),
                diagnoses
        );

        List<PatientServiceAndProduct> products = invoiceItems.stream()
                .map(FinancialDocumentItem::getPatientServiceProductId)
                .filter(Objects::nonNull)
                .map(productById::get)
                .filter(Objects::nonNull)
                .toList();

        // A dental (oral) claim sends its dental treatment as ORAL-HEALTH-OP with the tooth, as the pre-authorization does.
        boolean oralClaim = claimType == WaseelClaimType.DENTAL;

        List<WaseelApprovalItem> mappedItems = approvalItemMapper.toWaseelItems(
                products,
                snapshot.insurancePlan() == null ? null : snapshot.insurancePlan().patientShare(),
                encounter,
                supportingInfo,
                true,
                oralClaim
        );

        Map<Long, WaseelApprovalItem> mappedByPspId = alignMappedItemsByProductOrder(
                products,
                mappedItems
        );

        List<Integer> diagnosisSequences = diagnoses.stream()
                .map(d -> d.sequence())
                .filter(Objects::nonNull)
                .toList();

        List<Integer> careTeamSequences = approvalCareTeamMapper
                .toWaseelCareTeam(encounter)
                .stream()
                .map(c -> c.sequence())
                .filter(Objects::nonNull)
                .toList();

        List<Integer> supportingInfoSequences = supportingInfo == null
                ? List.of()
                : supportingInfo.stream()
                .map(s -> s.sequence())
                .filter(Objects::nonNull)
                .toList();

        List<WaseelApprovalItem> claimItems = new ArrayList<>();
        Set<Integer> consumedLabTestSequences = new LinkedHashSet<>();
        int sequence = 1;
        for (FinancialDocumentItem invoiceItem : invoiceItems) {
            Long pspId = invoiceItem.getPatientServiceProductId();
            PatientServiceAndProduct invoiceProduct =
                    pspId == null ? null : productById.get(pspId);
            if (invoiceProduct != null && invoiceProduct.isUncoveredCashItem()) {
                continue;
            }

            WaseelApprovalItem base = pspId == null ? null : mappedByPspId.get(pspId);

            if (base == null && pspId != null) {
                PatientServiceAndProduct product = productById.get(pspId);
                if (product != null) {
                    List<WaseelApprovalItem> single = approvalItemMapper.toWaseelItems(
                            List.of(product),
                            snapshot.insurancePlan() == null
                                    ? null
                                    : snapshot.insurancePlan().patientShare(),
                            encounter,
                            supportingInfo,
                            true,
                            oralClaim
                    );
                    base = single.isEmpty() ? null : single.get(0);
                }
            }

            if (base == null) {
                throw new BadRequestAlertException(
                        "Unable to map invoice item to Waseel claim item. patientServiceProductId="
                                + pspId,
                        "claim",
                        "item.mapping.failed"
                );
            }

            BigDecimal payerShare = money(invoiceItem.getInsuranceShareAmount());
            BigDecimal patientShare = money(invoiceItem.getPatientShareAmount());
            BigDecimal net = money(invoiceItem.getNetAmount());
            if (payerShare.signum() > 0 && patientShare.signum() == 0) {
                // Insurance claim invoice lines carry insurance share as net
                patientShare = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                payerShare = net;
            }

            Integer quantity = invoiceItem.getQuantity() == null
                    ? base.quantity()
                    : invoiceItem.getQuantity().intValue();

            int itemSequence = sequence++;
            boolean laboratoryItem = isLaboratoryClaimItem(base.type(), invoiceProduct);
            LaboratoryItemSupportingInfoLinker.ItemSupportingInfoLink supportingInfoLink =
                    LaboratoryItemSupportingInfoLinker.sequencesForItem(
                            laboratoryItem,
                            invoiceProduct == null ? null : invoiceProduct.getDiagnosticTestId(),
                            laboratoryOrderTestId(invoiceProduct),
                            supportingInfo,
                            supportingInfoSequences,
                            labTestSources,
                            consumedLabTestSequences
                    );
            if (laboratoryItem) {
                if (supportingInfoLink.labTestsOnClaim() > 1 && !supportingInfoLink.matchedByIdentity()) {
                    log.warn(
                            "[CLAIM_BUILD] Laboratory item {} code {} had no result match. Another test's lab result was not linked. diagnosticTestId={} orderTestId={} encounterId={}",
                            itemSequence,
                            base.itemCode(),
                            invoiceProduct == null ? null : invoiceProduct.getDiagnosticTestId(),
                            laboratoryOrderTestId(invoiceProduct),
                            encounterId
                    );
                } else {
                    log.info(
                            "[CLAIM_BUILD] Laboratory item {} code {} linkedLabTestSequence={} encounterId={}",
                            itemSequence,
                            base.itemCode(),
                            supportingInfoLink.linkedLabTestSequence(),
                            encounterId
                    );
                }
            }

            boolean medicationItem = isMedicationClaimItem(base.type(), invoiceProduct);
            MedicationDaysSupplyLinker.ItemDaysSupplyLink daysSupplyLink =
                    MedicationDaysSupplyLinker.sequencesForItem(
                            medicationItem,
                            supportingInfoLink.sequences(),
                            base.supportingInfoSequence(),
                            supportingInfo
                    );
            if (base.type() != null
                    && "MEDICATION-CODES".equalsIgnoreCase(base.type().trim())
                    && daysSupplyLink.daysSupplySequence() == null) {
                log.warn(
                        "[CLAIM_BUILD] Medication item {} code {} has no days-supply link. encounterId={}",
                        itemSequence,
                        base.itemCode(),
                        encounterId
                );
            }

            WaseelApprovalItem enriched = approvalItemMapper.withInvoiceAmounts(
                    withSequences(
                            base,
                            itemSequence,
                            daysSupplyLink.sequences(),
                            careTeamSequences,
                            diagnosisSequences
                    ),
                    insuranceInvoice.getDocumentNumber(),
                    invoiceItem.getUnitPrice(),
                    invoiceItem.getGrossAmount(),
                    invoiceItem.getDiscountAmount(),
                    invoiceItem.getTaxAmount(),
                    taxPercentByChargeLine.get(invoiceItem.getBillingChargeLineId()),
                    net,
                    patientShare,
                    payerShare,
                    quantity
            );
            claimItems.add(enriched);
        }

        LocalDate claimDate = encounter.getEncounterDate() != null
                ? encounter.getEncounterDate()
                : LocalDate.now();
        LocalDate accountingPeriod = resolveAccountingPeriod(claimDate);

        WaseelClaimPreAuthorizationInfo preAuthInfo = buildClaimPreAuthorizationInfo(
                snapshot,
                primaryPreAuth,
                nphiesId,
                encounter,
                claimDate,
                accountingPeriod,
                claimType,
                claimSubType
        );

        WaseelClaimEncounter claimEncounter = buildClaimEncounter(encounter, nphiesId, claimDate, claimSubType);

        preAuthInfo = withFollowUpEpisode(preAuthInfo, encounter, primaryPreAuth);

        List<String> preAuthRefNos = collectPreAuthRefNos(preAuths, primaryPreAuth);
        // Follow Up Setup: approvals of the first visit reused by this follow up are referenced too
        List<PreAuthorizationRequest> reusedApprovals = followUpClaimPolicy.reusedApprovals(encounter).stream()
                .filter(this::isUsablePreAuthorization)
                .toList();
        if (!reusedApprovals.isEmpty()) {
            Set<String> refs = new LinkedHashSet<>(preAuthRefNos);
            reusedApprovals.forEach(p -> addPreAuthRef(refs, p));
            preAuthRefNos = new ArrayList<>(refs);
        }

        String episodeId = preAuthInfo.episodeId();
        String provClaimNo = buildProvClaimNo(episodeId, encounter, insuranceInvoice, claimType);
        String uploadName = buildUploadName(encounter, insuranceInvoice);

        String patientFileNumber = resolvePatientFileNumber(encounter, snapshot);

        BigDecimal totalNet = claimItems.stream()
                .map(WaseelApprovalItem::net)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        WaseelClaimRequest claimRequest = new WaseelClaimRequest(
                Boolean.TRUE.equals(snapshot.transfer()) ? Boolean.TRUE : null,
                Boolean.TRUE.equals(snapshot.isNewBorn()),
                snapshot.beneficiary(),
                subscriber,
                destinationId,
                snapshot.insurancePlan(),
                preAuthInfo,
                supportingInfo,
                diagnoses,
                approvalCareTeamMapper.toWaseelCareTeam(encounter),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                claimEncounter,
                claimItems,
                totalNet,
                null,
                patientFileNumber,
                null,
                provClaimNo,
                preAuthRefNos.isEmpty() ? null : preAuthRefNos
        );

        log.info(
                "[CLAIM_BUILD] Built claim for encounterId={} invoiceId={} type={} subType={} items={} preAuthId={} payments={}",
                encounterId,
                insuranceInvoice.getId(),
                claimType,
                claimSubType,
                claimItems.size(),
                primaryPreAuth == null ? null : primaryPreAuth.getId(),
                payments.size()
        );

        return new ClaimBuildResult(
                claimRequest,
                primaryPreAuth,
                invoiceItems,
                chargeLines,
                payments,
                uploadName,
                provClaimNo,
                claimType,
                claimSubType
        );
    }

    /**
     * The applied tax rate of each charge line, from its latest active pricing snapshot.
     * Fixed-amount tax has no rate, so it is left out.
     */
    static Map<Long, BigDecimal> taxPercentByChargeLine(List<BillingPricingSnapshot> latestFirst) {
        Map<Long, BigDecimal> rates = new HashMap<>();
        for (BillingPricingSnapshot snapshot : latestFirst) {
            Long chargeLineId = snapshot.getChargeLine().getId();
            if (rates.containsKey(chargeLineId)) {
                continue;
            }
            rates.put(
                    chargeLineId,
                    snapshot.getTaxType() == TaxType.PERCENTAGE ? snapshot.getTaxRate() : BigDecimal.ZERO
            );
        }
        return rates;
    }

    private Map<Long, WaseelApprovalItem> alignMappedItemsByProductOrder(
            List<PatientServiceAndProduct> products,
            List<WaseelApprovalItem> mappedItems
    ) {
        Map<Long, WaseelApprovalItem> result = new LinkedHashMap<>();
        int index = 0;
        for (PatientServiceAndProduct product : products) {
            if (product.getId() == null) {
                continue;
            }
            if (index < mappedItems.size()) {
                result.put(product.getId(), mappedItems.get(index));
            }
            index++;
        }
        return result;
    }

    private List<PatientServiceAndProduct> loadInvoiceProducts(List<FinancialDocumentItem> invoiceItems) {
        List<Long> pspIds = invoiceItems.stream()
                .map(FinancialDocumentItem::getPatientServiceProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (pspIds.isEmpty()) {
            throw new BadRequestAlertException(
                    "Invoice items are missing patient service/product references",
                    "claim",
                    "invoice.products.missing"
            );
        }

        Map<Long, PatientServiceAndProduct> byId = patientServiceAndProductRepository
                .findAllById(pspIds)
                .stream()
                .collect(Collectors.toMap(PatientServiceAndProduct::getId, Function.identity()));

        List<PatientServiceAndProduct> ordered = new ArrayList<>();
        for (Long id : pspIds) {
            PatientServiceAndProduct product = byId.get(id);
            if (product == null) {
                throw new BadRequestAlertException(
                        "Patient service/product not found for invoice item: " + id,
                        "claim",
                        "product.notFound"
                );
            }
            ordered.add(product);
        }
        return ordered;
    }

    private boolean isMedicationClaimItem(String waseelType, PatientServiceAndProduct product) {
        if (waseelType != null && "MEDICATION-CODES".equalsIgnoreCase(waseelType.trim())) {
            return true;
        }
        return product != null && product.getBillingItemType() == BillingItemTypes.MEDICATION;
    }

    private boolean isLaboratoryClaimItem(String waseelType, PatientServiceAndProduct product) {
        if (waseelType != null && "LABORATORY".equalsIgnoreCase(waseelType.trim())) {
            return true;
        }
        if (product == null || product.getBillingItemType() == null) {
            return false;
        }
        BillingItemTypes billingType = product.getBillingItemType();
        return billingType == BillingItemTypes.LABORATORY || billingType == BillingItemTypes.PATHOLOGY;
    }

    private Long laboratoryOrderTestId(PatientServiceAndProduct product) {
        if (product == null || product.getServiceSource() != ServiceSource.LABORATORY) {
            return null;
        }
        return product.getSourceId();
    }

    private WaseelApprovalItem withSequences(
            WaseelApprovalItem item,
            int sequence,
            List<Integer> supportingInfoSequences,
            List<Integer> careTeamSequences,
            List<Integer> diagnosisSequences
    ) {
        return new WaseelApprovalItem(
                sequence,
                item.type(),
                item.itemCode(),
                item.itemDescription(),
                item.nonStandardCode(),
                item.nonStandardDesc(),
                item.isPackage(),
                item.isMaternity(),
                item.bodySite(),
                item.subSite(),
                item.quantity(),
                item.quantityCode(),
                item.unitPrice(),
                item.discount(),
                item.factor(),
                item.taxPercent(),
                item.patientSharePercent(),
                item.net(),
                item.tax(),
                item.patientShare(),
                item.payerShare(),
                item.startDate(),
                item.endDate(),
                supportingInfoSequences,
                careTeamSequences.isEmpty() ? List.of(1) : careTeamSequences,
                diagnosisSequences.isEmpty() ? List.of(1) : diagnosisSequences,
                item.invoiceNo(),
                item.itemDetails()
        );
    }

    private PreAuthorizationRequest selectPrimaryPreAuthorization(
            List<PreAuthorizationRequest> preAuths,
            WaseelClaimType claimType
    ) {
        if (preAuths == null || preAuths.isEmpty()) {
            return null;
        }

        PreAuthorizationRequest matchingType = preAuths.stream()
                .filter(preAuth -> matchesClaimType(preAuth, claimType))
                .filter(preAuth -> preAuth.getApprovalResponseId() != null)
                .findFirst()
                .orElseGet(() -> preAuths.stream()
                        .filter(preAuth -> matchesClaimType(preAuth, claimType))
                        .findFirst()
                        .orElse(null));

        if (matchingType != null) {
            return matchingType;
        }

        return preAuths.stream()
                .filter(preAuth -> preAuth.getApprovalResponseId() != null)
                .findFirst()
                .orElse(preAuths.get(0));
    }

    private boolean matchesClaimType(PreAuthorizationRequest preAuth, WaseelClaimType claimType) {
        if (preAuth == null || preAuth.getPreauthType() == null || claimType == null) {
            return false;
        }
        return claimType == WaseelClaimType.fromWaseelCode(preAuth.getPreauthType());
    }

    private WaseelClaimPreAuthorizationInfo buildClaimPreAuthorizationInfo(
            WaseelApprovalEligibilitySnapshot snapshot,
            PreAuthorizationRequest preAuth,
            String nphiesId,
            PatientEncounter encounter,
            LocalDate claimDate,
            LocalDate accountingPeriod,
            WaseelClaimType claimType,
            WaseelClaimSubType claimSubType
    ) {
        String eligibilityResponseId = snapshot.eligibilityResponseId();
        String eligibilityResponseUrl = snapshot.eligibilityResponseUrl();
        String episodeId;
        String type = claimType.waseelCode();
        String subType = claimSubType.waseelCode();
        String payeeType = "provider";
        Long payeeId = parseLong(nphiesId);
        String preAuthResponseId = null;
        LocalDate dateOrdered = claimDate;
        LocalDate eligibilityOfflineDate = null;
        String eligibilityOfflineId = null;

        if (preAuth != null) {
            if (preAuth.getEpisodeId() != null && !preAuth.getEpisodeId().isBlank()) {
                episodeId = preAuth.getEpisodeId();
            } else {
                episodeId = resolveEpisodeId(encounter);
            }
            if (preAuth.getPayeeType() != null) {
                payeeType = preAuth.getPayeeType();
            }
            if (preAuth.getPayeeId() != null) {
                payeeId = preAuth.getPayeeId();
            }
            if (preAuth.getApprovalResponseId() != null) {
                preAuthResponseId = String.valueOf(preAuth.getApprovalResponseId());
            }
            if (preAuth.getDateOrdered() != null) {
                dateOrdered = preAuth.getDateOrdered();
            }
            eligibilityOfflineDate = preAuth.getEligibilityOfflineDate();
            eligibilityOfflineId = preAuth.getEligibilityOfflineId();
            if (preAuth.getEligibilityResponseId() != null && !preAuth.getEligibilityResponseId().isBlank()) {
                eligibilityResponseId = preAuth.getEligibilityResponseId();
            }
            if (preAuth.getEligibilityResponseUrl() != null && !preAuth.getEligibilityResponseUrl().isBlank()) {
                eligibilityResponseUrl = preAuth.getEligibilityResponseUrl();
            }
        } else {
            episodeId = resolveEpisodeId(encounter);
        }

        return new WaseelClaimPreAuthorizationInfo(
                dateOrdered,
                type,
                subType,
                payeeId,
                payeeType,
                eligibilityOfflineId,
                eligibilityOfflineDate,
                eligibilityResponseId,
                claimDate,
                claimDate,
                preAuthResponseId,
                preAuthResponseId == null ? null : PRE_AUTH_IDENTIFIER_URL,
                eligibilityResponseUrl,
                null,
                episodeId,
                accountingPeriod
        );
    }

    private LocalDate resolveAccountingPeriod(LocalDate claimDate) {
        LocalDate today = LocalDate.now();
        LocalDate candidate = claimDate == null ? today : claimDate;
        if (!candidate.isBefore(today)) {
            return today.minusDays(1);
        }
        return candidate;
    }

    private List<WaseelApprovalDiagnosis> resolveClaimDiagnoses(Long encounterId) {
        List<WaseelApprovalDiagnosis> visitDiagnoses = claimEncounterCopyRepository.findByEncounterId(encounterId)
                .map(ClaimEncounterCopy::getId)
                .map(copyId -> approvalDiagnosisMapper.toWaseelClaimDiagnosisList(
                        claimEncounterDiagnosisRepository.findByClaimEncounterCopyId(copyId)
                ))
                .orElseGet(() -> approvalDiagnosisMapper.toWaseelDiagnosisList(
                        patientDiagnosisRepository.findByEncounterId(encounterId)
                ));
        return ApprovalDiagnosisMapper.withSinglePrincipal(visitDiagnoses);
    }

    private WaseelClaimEncounter buildClaimEncounter(
            PatientEncounter encounter,
            String nphiesId,
            LocalDate claimDate,
            WaseelClaimSubType claimSubType
    ) {
        var approvalEncounter = encounterMapper.toWaseelEncounter(encounter, nphiesId);
        boolean emergency = claimSubType == WaseelClaimSubType.EMERGENCY
                || (encounter != null && encounter.getEncounterType() == EncounterType.EMERGENCY);

        WaseelEncounterEmergency encounterEmergency = null;
        if (emergency) {
            EmergencyTriage triage = encounter != null && encounter.getId() != null
                    ? emergencyTriageRepository
                            .findTopByEncounter_IdOrderByCreatedDateDesc(encounter.getId())
                            .orElse(null)
                    : null;
            encounterEmergency = WaseelEmergencyEncounterMapper.toEncounterEmergency(
                    encounter,
                    triage,
                    claimDate
            );
        }

        return new WaseelClaimEncounter(
                "Finished",
                emergency ? "EMER" : "AMB",
                approvalEncounter.serviceType() == null ? "" : approvalEncounter.serviceType(),
                claimDate,
                claimDate,
                approvalEncounter.serviceEventType(),
                approvalEncounter.serviceProvider(),
                null,
                "",
                encounterEmergency
        );
    }

    private List<String> collectPreAuthRefNos(
            List<PreAuthorizationRequest> preAuths,
            PreAuthorizationRequest primary
    ) {
        Set<String> refs = new LinkedHashSet<>();
        if (primary != null) {
            addPreAuthRef(refs, primary);
        }
        for (PreAuthorizationRequest preAuth : preAuths) {
            addPreAuthRef(refs, preAuth);
        }
        return new ArrayList<>(refs);
    }

    private void addPreAuthRef(Set<String> refs, PreAuthorizationRequest preAuth) {
        if (preAuth == null) {
            return;
        }
        if (preAuth.getPreAuthRefNo() != null && !preAuth.getPreAuthRefNo().isBlank()) {
            refs.add(preAuth.getPreAuthRefNo().trim());
        } else if (preAuth.getApprovalResponseId() != null) {
            refs.add(String.valueOf(preAuth.getApprovalResponseId()));
        }
    }

    private boolean isUsablePreAuthorization(PreAuthorizationRequest preAuth) {
        if (preAuth == null) {
            return false;
        }
        String status = preAuth.getStatus();
        if (status == null) {
            return preAuth.getApprovalResponseId() != null;
        }
        String normalized = status.trim().toLowerCase();
        return normalized.contains("approv")
                || normalized.contains("partial")
                || normalized.contains("pended")
                || normalized.contains("queued")
                || preAuth.getApprovalResponseId() != null;
    }

    /**
     * Waseel matches claims by provider claim number, so every claim type of one invoice needs its own number:
     * the invoice's claim reference stays with the first claim type that used it, and another type adds its code.
     */
    private String buildProvClaimNo(
            String episodeId,
            PatientEncounter encounter,
            FinancialDocument invoice,
            WaseelClaimType claimType
    ) {
        if (invoice.getClaimReference() != null && !invoice.getClaimReference().isBlank()) {
            String reference = invoice.getClaimReference();
            boolean takenByAnotherType = claimRequestRepository
                    .existsByFinancialDocumentIdAndProvClaimNoAndClaimTypeNot(invoice.getId(), reference, claimType);
            return takenByAnotherType ? reference + "-" + claimType.waseelCode().toUpperCase(Locale.ROOT) : reference;
        }
        String episode = episodeId == null || episodeId.isBlank()
                ? resolveEpisodeId(encounter)
                : episodeId;
        return episode
                + "_"
                + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                + "_"
                + String.format("%06d", System.currentTimeMillis() % 1_000_000);
    }

    private String buildUploadName(PatientEncounter encounter, FinancialDocument invoice) {
        String encounterNo = encounter.getEncounterNumber() == null
                ? String.valueOf(encounter.getId())
                : encounter.getEncounterNumber();
        return "CLM-" + encounterNo + "-" + invoice.getId() + "-" + System.currentTimeMillis();
    }

    /**
     * Follow Up Setup (CLAIM_MODE = SAME_EPISODE): a follow up claim without its own pre-authorization episode
     * is sent under the first visit episode (the episode of its pre-authorization, else its encounter number),
     * so the payer sees it linked to the first visit.
     */
    private WaseelClaimPreAuthorizationInfo withFollowUpEpisode(
            WaseelClaimPreAuthorizationInfo info,
            PatientEncounter encounter,
            PreAuthorizationRequest primaryPreAuth
    ) {
        if (primaryPreAuth != null && primaryPreAuth.getEpisodeId() != null && !primaryPreAuth.getEpisodeId().isBlank()) {
            return info;
        }
        Optional<PatientEncounter> firstVisit = followUpClaimPolicy.sharedEpisodeIndexVisit(encounter);
        if (firstVisit.isEmpty()) {
            return info;
        }
        String firstVisitEpisode = followUpClaimPolicy.preAuthorizationsOf(firstVisit.get().getId()).stream()
                .map(PreAuthorizationRequest::getEpisodeId)
                .filter(id -> id != null && !id.isBlank())
                .findFirst()
                .orElseGet(() -> resolveEpisodeId(firstVisit.get()));
        log.info("[CLAIM_BUILD] Follow up encounterId={} claimed under first visit episode {} (encounterId={})",
                encounter.getId(), firstVisitEpisode, firstVisit.get().getId());
        return new WaseelClaimPreAuthorizationInfo(
                info.dateOrdered(),
                info.type(),
                info.subType(),
                info.payeeId(),
                info.payeeType(),
                info.eligibilityOfflineId(),
                info.eligibilityOfflineDate(),
                info.eligibilityResponseId(),
                info.billableStart(),
                info.billableEnd(),
                info.preAuthResponseId(),
                info.preAuthIdentifierUrl(),
                info.eligibilityResponseUrl(),
                info.preAuthOfflineDate(),
                firstVisitEpisode,
                info.accountingPeriod()
        );
    }

    private String resolveEpisodeId(PatientEncounter encounter) {
        if (encounter.getEncounterNumber() != null && !encounter.getEncounterNumber().isBlank()) {
            return encounter.getEncounterNumber();
        }
        return String.valueOf(encounter.getId());
    }

    private String resolvePatientFileNumber(
            PatientEncounter encounter,
            WaseelApprovalEligibilitySnapshot snapshot
    ) {
        if (snapshot != null
                && snapshot.beneficiary() != null
                && snapshot.beneficiary().fileId() != null
                && !snapshot.beneficiary().fileId().isBlank()) {
            return snapshot.beneficiary().fileId();
        }
        Patient patient = encounter.getPatient();
        if (patient != null
                && patient.getMedicalRecordNumber() != null
                && !patient.getMedicalRecordNumber().isBlank()) {
            return patient.getMedicalRecordNumber();
        }
        return encounter.getEncounterNumber();
    }

    private WaseelApprovalSubscriber buildSubscriber(PatientEncounter encounter) {
        if (encounter.getPatient() == null || encounter.getPatient().getId() == null) {
            throw new BadRequestAlertException(
                    "Encounter patient is required for subscriber",
                    "claim",
                    "subscriber.patient.required"
            );
        }

        PatientRelation relation = patientRelationRepository
                .findFirstByPatientIdAndRelationTypeInOrderByIdAsc(
                        encounter.getPatient().getId(),
                        List.of(RelationType.MOTHER, RelationType.FATHER)
                )
                .orElseThrow(() -> new BadRequestAlertException(
                        "Subscriber is required for newborn claim",
                        "claim",
                        "subscriber.required"
                ));

        if (relation.getRelativePatient() == null) {
            throw new BadRequestAlertException(
                    "Subscriber relative patient is required",
                    "claim",
                    "subscriber.relativePatient.required"
            );
        }

        return approvalSubscriberMapper.toSubscriber(relation.getRelativePatient());
    }

    private String resolveDestinationId(WaseelApprovalEligibilitySnapshot snapshot) {
        if (snapshot.insurancePlan() == null) {
            throw new BadRequestAlertException(
                    "Insurance plan is required to resolve destination ID",
                    "claim",
                    "insurancePlan.required"
            );
        }

        String tpaNphiesId = snapshot.insurancePlan().tpaNphiesId();
        if (tpaNphiesId != null && !tpaNphiesId.isBlank()) {
            return tpaNphiesId;
        }

        String payerNphiesId = snapshot.insurancePlan().payerNphiesId();
        if (payerNphiesId != null && !payerNphiesId.isBlank()) {
            return payerNphiesId;
        }

        throw new BadRequestAlertException(
                "Destination ID is required. Payer/TPA NPHIES ID is missing.",
                "claim",
                "destinationId.required"
        );
    }

    private String resolveNphiesId() {
        if (waseelApiProperties.nphiesId() != null && !waseelApiProperties.nphiesId().isBlank()) {
            return waseelApiProperties.nphiesId();
        }
        throw new BadRequestAlertException(
                "Waseel NPHIES ID is required. Please configure waseel.api.nphies-id.",
                "claim",
                "waseel.nphiesId.required"
        );
    }

    private Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private BigDecimal money(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : value.setScale(2, RoundingMode.HALF_UP);
    }
}
