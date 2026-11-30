package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.dto.CoverageContractResolveDtos;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.integration.waseel.service.EncounterInsuranceEligibilityService;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Reads "Approval Coverage Co." from the matched coverage contract.
 *
 * NPHIES contracts use the local approval flow: the contract pre-approval decides,
 * a local request is opened, and nothing is sent to Waseel (no eligibility check,
 * no Waseel submission, no price-list / payor-plan pre-auth flags).
 * HYBRID contracts keep the Waseel flow: the Waseel online contract decides first,
 * then the coverage contract adds its own pre-approval, and requests go to Waseel.
 * Any other value keeps the existing Waseel flow unchanged.
 */
@Service
public class CoverageApprovalRoutingService {

    static final String LOCAL_APPROVAL_COMPANY = "NPHIES";
    static final String HYBRID_APPROVAL_COMPANY = "HYBRID";

    private static final Logger LOG = LoggerFactory.getLogger(CoverageApprovalRoutingService.class);

    public enum ApprovalRoute {
        WASEEL,
        LOCAL,
        HYBRID
    }

    private final CoverageContractShareService coverageContractShareService;
    private final EncounterInsuranceEligibilityService encounterInsuranceEligibilityService;
    private final PatientInsuranceRepository patientInsuranceRepository;

    public CoverageApprovalRoutingService(
            CoverageContractShareService coverageContractShareService,
            EncounterInsuranceEligibilityService encounterInsuranceEligibilityService,
            PatientInsuranceRepository patientInsuranceRepository
    ) {
        this.coverageContractShareService = coverageContractShareService;
        this.encounterInsuranceEligibilityService = encounterInsuranceEligibilityService;
        this.patientInsuranceRepository = patientInsuranceRepository;
    }

    public static ApprovalRoute routeOf(CoverageContractResolveDtos.Response resolved) {
        if (resolved == null || !resolved.matched() || resolved.contract() == null) {
            return ApprovalRoute.WASEEL;
        }
        String company = resolved.contract().approvalCoverageCompany();
        if (company == null) {
            return ApprovalRoute.WASEEL;
        }
        if (LOCAL_APPROVAL_COMPANY.equalsIgnoreCase(company.trim())) {
            return ApprovalRoute.LOCAL;
        }
        if (HYBRID_APPROVAL_COMPANY.equalsIgnoreCase(company.trim())) {
            return ApprovalRoute.HYBRID;
        }
        return ApprovalRoute.WASEEL;
    }

    public static boolean usesLocalApproval(CoverageContractResolveDtos.Response resolved) {
        return routeOf(resolved) == ApprovalRoute.LOCAL;
    }

    public static boolean usesHybridApproval(CoverageContractResolveDtos.Response resolved) {
        return routeOf(resolved) == ApprovalRoute.HYBRID;
    }

    public ApprovalRoute route(PatientInsurance insurance, PatientServiceAndProduct item) {
        if (insurance == null) {
            return ApprovalRoute.WASEEL;
        }
        try {
            return routeOf(coverageContractShareService.resolveVisitContract(insurance, item));
        } catch (RuntimeException exception) {
            LOG.warn(
                    "[APPROVAL_ROUTING] Contract could not be read for patientInsuranceId={}",
                    insurance.getId(),
                    exception
            );
            return ApprovalRoute.WASEEL;
        }
    }

    public boolean usesLocalApproval(PatientInsurance insurance, PatientServiceAndProduct item) {
        return route(insurance, item) == ApprovalRoute.LOCAL;
    }

    public ApprovalRoute encounterRoute(Long encounterId) {
        ApprovalRoute route = routeOf(resolveEncounterContract(encounterId));
        if (route == ApprovalRoute.LOCAL) {
            LOG.info("[APPROVAL_ROUTING] encounterId={} uses the local NPHIES approval flow (no Waseel)", encounterId);
        } else if (route == ApprovalRoute.HYBRID) {
            LOG.info("[APPROVAL_ROUTING] encounterId={} uses the HYBRID flow (Waseel first, then the coverage contract)", encounterId);
        }
        return route;
    }

    public boolean encounterUsesLocalApproval(Long encounterId) {
        return encounterRoute(encounterId) == ApprovalRoute.LOCAL;
    }

    /**
     * True when the visit matches a coverage contract whose approvals go to Waseel
     * (WASEEL, HYBRID or no Approval Coverage Co.). False for NPHIES and for visits with no contract.
     */
    public boolean encounterHasWaseelCoverageContract(Long encounterId) {
        CoverageContractResolveDtos.Response resolved = resolveEncounterContract(encounterId);
        return resolved != null && resolved.matched() && routeOf(resolved) != ApprovalRoute.LOCAL;
    }

    private CoverageContractResolveDtos.Response resolveEncounterContract(Long encounterId) {
        if (encounterId == null) {
            return null;
        }
        Long insuranceId = encounterInsuranceEligibilityService.resolveEncounterPatientInsuranceId(encounterId);
        PatientInsurance insurance = insuranceId == null
                ? null
                : patientInsuranceRepository.findById(insuranceId).orElse(null);
        if (insurance == null) {
            return null;
        }
        try {
            return coverageContractShareService.resolveVisitContract(
                    insurance,
                    PatientServiceAndProduct.builder().encounterId(encounterId).build()
            );
        } catch (RuntimeException exception) {
            LOG.warn(
                    "[APPROVAL_ROUTING] Contract could not be read for patientInsuranceId={}",
                    insurance.getId(),
                    exception
            );
            return null;
        }
    }
}
