package com.dazzle.asklepios.service.dto.coverageLetter;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Create / update payload of a coverage letter.
 *
 * @param copaymentPercent patient copayment percent; leave empty to take the payer contract copayment
 * @param coverageLimit    total payer amount over the whole letter; leave empty for no limit
 * @param serviceIds       services the letter is limited to; leave empty to cover every service
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CoverageLetterSaveDTO(
        @NotNull Long patientId,

        @NotBlank
        @Size(max = 100)
        String referralId,

        @NotBlank
        @Size(max = 255)
        String referralName,

        @NotNull Long payorId,

        @NotNull LocalDate validFrom,

        @NotNull LocalDate validTo,

        @DecimalMin("0")
        @DecimalMax("100")
        BigDecimal copaymentPercent,

        @DecimalMin(value = "0", inclusive = false)
        BigDecimal coverageLimit,

        List<Long> serviceIds,

        @Size(max = 4000)
        String notes
) {
}
