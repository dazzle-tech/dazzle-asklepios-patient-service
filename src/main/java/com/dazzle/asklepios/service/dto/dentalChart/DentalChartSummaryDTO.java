package com.dazzle.asklepios.service.dto.dentalChart;

import com.dazzle.asklepios.domain.DentalChart;
import com.dazzle.asklepios.domain.enumeration.DentalChartStatus;
import com.dazzle.asklepios.domain.enumeration.DentalChartType;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

public record DentalChartSummaryDTO(
        Long id,
        Long patientId,
        Long encounterId,
        Instant chartDate,
        DentalChartType chartType,
        DentalChartStatus status,
        String encounterNumber,
        LocalDate encounterDate,
        LocalTime encounterTime,
        String encounterType
) implements Serializable {

    public static DentalChartSummaryDTO fromEntity(DentalChart entity) {
        return new DentalChartSummaryDTO(
                entity.getId(),
                entity.getPatient().getId(),
                entity.getEncounter().getId(),
                entity.getChartDate(),
                entity.getChartType(),
                entity.getStatus(),
                entity.getEncounter().getEncounterNumber(),
                entity.getEncounter().getEncounterDate(),
                entity.getEncounter().getEncounterTime(),
                entity.getEncounter().getEncounterType() != null
                        ? entity.getEncounter().getEncounterType().name()
                        : null
        );
    }
}
