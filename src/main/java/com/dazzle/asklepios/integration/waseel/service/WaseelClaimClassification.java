package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.ServiceSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Splits invoice lines into Waseel claim types: dental procedures → Dental, medications → Pharmacy,
 * everything else → Professional. A dental visit is claimed as one Dental (oral) claim: its services, imaging and
 * laboratory lines go with the dental procedures, as Waseel allows these service types on a dental claim
 * (GapSheet, sheet "ServiceTypesForClaimTypes"). Other procedures stay Professional, which a dental claim does not
 * accept.
 */
@Component
@RequiredArgsConstructor
public class WaseelClaimClassification {

    /** Lines of a dental visit that Waseel accepts on the dental claim besides the dental procedures. */
    private static final Set<BillingItemTypes> DENTAL_VISIT_TYPES = Set.of(
            BillingItemTypes.SERVICE,
            BillingItemTypes.RADIOLOGY,
            BillingItemTypes.LABORATORY,
            BillingItemTypes.PATHOLOGY
    );

    private static final List<ClaimStatus> OPEN_CLAIM_STATUSES = List.of(
            ClaimStatus.SUBMITTING,
            ClaimStatus.SUBMITTED,
            ClaimStatus.ACCEPTED
    );

    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimItemRepository claimItemRepository;

    public WaseelClaimType classify(PatientServiceAndProduct product, boolean dentalVisit) {
        if (product == null) {
            return WaseelClaimType.PROFESSIONAL;
        }
        if (product.getBillingItemType() == BillingItemTypes.MEDICATION) {
            return WaseelClaimType.PHARMACY;
        }
        if (product.getServiceSource() == ServiceSource.DENTAL_PROCEDURE) {
            return WaseelClaimType.DENTAL;
        }
        if (dentalVisit && DENTAL_VISIT_TYPES.contains(product.getBillingItemType())) {
            return WaseelClaimType.DENTAL;
        }
        return WaseelClaimType.PROFESSIONAL;
    }

    public boolean isClaimableForType(PatientServiceAndProduct product, WaseelClaimType claimType, boolean dentalVisit) {
        if (product == null || product.isUncoveredCashItem() || claimType == null) {
            return false;
        }
        return classify(product, dentalVisit) == claimType;
    }

    /**
     * The lines of one invoice claimed under this claim type. A line already in an open claim of another type
     * (for example a consultation sent as Professional before dental visits were claimed as one) is left there,
     * so no line is claimed twice.
     */
    public List<FinancialDocumentItem> claimableItems(
            Long invoiceId,
            List<FinancialDocumentItem> invoiceItems,
            Map<Long, PatientServiceAndProduct> productsById,
            WaseelClaimType claimType
    ) {
        List<PatientServiceAndProduct> products = invoiceItems.stream()
                .map(item -> product(item, productsById))
                .filter(Objects::nonNull)
                .toList();
        boolean dentalVisit = isDentalVisit(products);
        Set<Long> claimedElsewhere = linesInOpenClaimsOfOtherTypes(invoiceId, claimType);
        return invoiceItems.stream()
                .filter(item -> !claimedElsewhere.contains(item.getId()))
                .filter(item -> isClaimableForType(product(item, productsById), claimType, dentalVisit))
                .toList();
    }

    /** An invoice with a dental procedure is a dental visit. */
    public boolean isDentalVisit(Collection<PatientServiceAndProduct> products) {
        return products.stream()
                .filter(Objects::nonNull)
                .anyMatch(product -> product.getServiceSource() == ServiceSource.DENTAL_PROCEDURE);
    }

    private Set<Long> linesInOpenClaimsOfOtherTypes(Long invoiceId, WaseelClaimType claimType) {
        if (invoiceId == null) {
            return Set.of();
        }
        List<Long> claimIds = claimRequestRepository.findByFinancialDocumentIdIn(List.of(invoiceId)).stream()
                .filter(claim -> claim.getClaimType() != null && claim.getClaimType() != claimType)
                .filter(claim -> OPEN_CLAIM_STATUSES.contains(claim.getStatus()))
                .map(ClaimRequest::getId)
                .toList();
        if (claimIds.isEmpty()) {
            return Set.of();
        }
        return claimItemRepository.findByClaimRequestIdIn(claimIds).stream()
                .map(ClaimItem::getFinancialDocumentItemId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private static PatientServiceAndProduct product(
            FinancialDocumentItem item,
            Map<Long, PatientServiceAndProduct> productsById
    ) {
        return item.getPatientServiceProductId() == null ? null : productsById.get(item.getPatientServiceProductId());
    }

    public boolean matchesEncounter(
            EncounterType encounterType,
            WaseelClaimType claimType,
            WaseelClaimSubType subType
    ) {
        if (claimType == null || subType == null) {
            return false;
        }
        if (claimType != WaseelClaimType.PROFESSIONAL) {
            return subType == WaseelClaimSubType.OUTPATIENT;
        }
        if (subType == WaseelClaimSubType.EMERGENCY) {
            return encounterType == EncounterType.EMERGENCY;
        }
        return encounterType == EncounterType.CLINIC || encounterType == EncounterType.DAYCASE;
    }

    /**
     * The sub type an encounter is claimed under. A requested sub type is kept only when the encounter fits it;
     * without one, the sub type follows the encounter type.
     *
     * @return null when the encounter cannot be claimed under this type and sub type
     */
    public WaseelClaimSubType matchingSubType(
            EncounterType encounterType,
            WaseelClaimType claimType,
            WaseelClaimSubType requestedSubType
    ) {
        WaseelClaimSubType subType = requestedSubType != null
                ? requestedSubType
                : resolveSubType(claimType, encounterType);
        return matchesEncounter(encounterType, claimType, subType) ? subType : null;
    }

    public WaseelClaimSubType resolveSubType(WaseelClaimType claimType, EncounterType encounterType) {
        if (claimType == WaseelClaimType.PROFESSIONAL && encounterType == EncounterType.EMERGENCY) {
            return WaseelClaimSubType.EMERGENCY;
        }
        return WaseelClaimSubType.OUTPATIENT;
    }

    public void assertTypeAndSubType(WaseelClaimType claimType, WaseelClaimSubType subType) {
        assertType(claimType);
        if (subType == null) {
            throw new BadRequestAlertException(
                    "Claim sub type is required",
                    "claim",
                    "claim.subType.required"
            );
        }
        if (claimType != WaseelClaimType.PROFESSIONAL && subType != WaseelClaimSubType.OUTPATIENT) {
            throw new BadRequestAlertException(
                    claimType.name() + " claims only support Outpatient sub type",
                    "claim",
                    "claim.subType.invalid"
            );
        }
    }

    /**
     * Statements may leave the sub type empty to include every sub type of the claim type.
     */
    public void assertTypeAndOptionalSubType(WaseelClaimType claimType, WaseelClaimSubType subType) {
        if (subType == null) {
            assertType(claimType);
            return;
        }
        assertTypeAndSubType(claimType, subType);
    }

    private void assertType(WaseelClaimType claimType) {
        if (claimType == null) {
            throw new BadRequestAlertException(
                    "Claim type is required",
                    "claim",
                    "claim.type.required"
            );
        }
    }

    public void assertEncounterMatches(
            EncounterType encounterType,
            WaseelClaimType claimType,
            WaseelClaimSubType subType
    ) {
        assertTypeAndSubType(claimType, subType);
        if (!matchesEncounter(encounterType, claimType, subType)) {
            throw new BadRequestAlertException(
                    "Invoice encounter type does not match the selected claim type and sub type",
                    "claim",
                    "claim.encounterType.mismatch"
            );
        }
    }
}
