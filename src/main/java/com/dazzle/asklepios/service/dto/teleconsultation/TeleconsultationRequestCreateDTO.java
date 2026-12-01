package com.dazzle.asklepios.service.dto.teleconsultation;

import com.dazzle.asklepios.domain.enumeration.TeleconsultationPriority;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record TeleconsultationRequestCreateDTO(
        @NotNull Long patientId,
        @NotNull Long facilityId,
        Long departmentId,
        @NotBlank String chiefComplaint,
        TeleconsultationPriority priority
) {
}
