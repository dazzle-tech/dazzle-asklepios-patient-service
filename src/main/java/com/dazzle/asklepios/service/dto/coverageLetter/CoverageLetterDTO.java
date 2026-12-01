package com.dazzle.asklepios.service.dto.coverageLetter;

import com.dazzle.asklepios.domain.enumeration.CoverageLetterCopaymentSource;
import com.dazzle.asklepios.domain.enumeration.CoverageLetterStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Coverage letter as shown to the user.
 *
 * @param patientInsuranceId the coverage account sent as {@code patientInsuranceId} when the
 *                           visit coverage type is COVERAGE_LETTER
 * @param consumedCoverage   payer amount already used on the letter
 * @param remainingCoverage  payer amount still available; null when the letter has no limit
 * @param inForceToday       active and valid today
 */
public record CoverageLetterDTO(
        Long id,
        Long patientId,
        Long patientInsuranceId,
        String referralId,
        String referralName,
        Long payorId,
        String payerName,
        LocalDate validFrom,
        LocalDate validTo,
        BigDecimal copaymentPercent,
        CoverageLetterCopaymentSource copaymentSource,
        BigDecimal coverageLimit,
        BigDecimal consumedCoverage,
        BigDecimal remainingCoverage,
        CoverageLetterStatus status,
        boolean inForceToday,
        String notes,
        List<CoveredServiceDTO> services,
        String createdBy,
        Instant createdDate
) {

    public record CoveredServiceDTO(
            Long serviceId,
            String serviceName,
            String serviceCode
    ) {
    }
}
