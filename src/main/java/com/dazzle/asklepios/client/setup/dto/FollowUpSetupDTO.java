package com.dazzle.asklepios.client.setup.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/** Follow up setup as returned by the setup service (GET /api/setup/follow-up-setup/resolve). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FollowUpSetupDTO(
        Long id,
        String billingType,
        Long payorId,
        Integer periodDays,
        Long departmentId,
        Long serviceId,
        String discountType,
        BigDecimal discountValue,
        Integer maxFollowUps,
        Boolean isActive,
        List<Rule> rules,
        List<VisitTier> visitTiers
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Rule(String ruleType, String ruleOption) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VisitTier(Integer visitNumber, String feeMode, String discountType, BigDecimal discountValue) {
    }
}
