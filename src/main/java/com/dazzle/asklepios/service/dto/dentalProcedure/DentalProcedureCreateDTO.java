package com.dazzle.asklepios.service.dto.dentalProcedure;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.List;

public record DentalProcedureCreateDTO(
        @NotNull Long patientId,
        @NotNull Long encounterId,
        // Required unless the procedure is for all teeth (checked against the procedure setup).
        List<@NotBlank String> toothNumbers,
        String surface,
        String anesthesiaUsed,
        BigDecimal dose,
        String unit,
        String fillingMaterial,
        @NotNull Long procedureId,
        Long serviceId,
        Long cdtCodeId,
        String notes,
        Boolean informedConsentObtained,
        String treatmentOutcome,
        Boolean acceptUncoveredAsCash
) implements Serializable {}