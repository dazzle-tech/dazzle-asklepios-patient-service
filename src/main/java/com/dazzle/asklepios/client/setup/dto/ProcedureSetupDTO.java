package com.dazzle.asklepios.client.setup.dto;

import com.dazzle.asklepios.domain.enumeration.Currency;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ProcedureSetupDTO(
        Long id,
        String name,
        String code,
        String categoryType,
        Boolean isAppointable,
        String indications,
        String contraindications,
        String preparationInstructions,
        String recoveryNotes,
        Boolean isActive,
        Long facilityId,
        Currency currency,
        BigDecimal price,
        Long billingRuleId,
        List<String> relatedSurfaces,
        Boolean appliesToAllTeeth
) {

    /** A dental procedure for the whole mouth: no teeth and no surface are chosen. */
    public boolean isForAllTeeth() {
        return Boolean.TRUE.equals(appliesToAllTeeth);
    }
}