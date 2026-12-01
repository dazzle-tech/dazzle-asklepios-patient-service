package com.dazzle.asklepios.service.dto.billing;

import com.dazzle.asklepios.domain.enumeration.PaymentTypes;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;

/**
 * @param insuranceVisit   a payer covers the visit (insurance or coverage letter)
 * @param coverageLetterId the coverage letter of the visit when coverageType is COVERAGE_LETTER
 */
public record EncounterCoverageDTO(
        Long encounterId,
        BillingCoverageType coverageType,
        Long patientInsuranceId,
        PaymentTypes paymentTypes,
        boolean insuranceVisit,
        boolean hasPendingPreAuthorization,
        Long coverageLetterId
) {}
