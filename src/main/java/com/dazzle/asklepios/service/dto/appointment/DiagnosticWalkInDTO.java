package com.dazzle.asklepios.service.dto.appointment;

import com.dazzle.asklepios.domain.enumeration.EncounterPriority;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Walk-in patient who came to do lab / radiology tests now (no booked slot).
 * The selected tests are split by type: lab tests go to the facility default lab
 * department and radiology tests to the default rad department, one visit each.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DiagnosticWalkInDTO(
        @NotNull(message = "facilityId is required") Long facilityId,
        @NotNull(message = "patientId is required") Long patientId,
        @NotNull(message = "practitionerId is required") Long practitionerId,
        @NotEmpty(message = "testIds is required") List<Long> testIds,
        EncounterPriority priority,
        Boolean isUrgent,
        String note
) {
}
