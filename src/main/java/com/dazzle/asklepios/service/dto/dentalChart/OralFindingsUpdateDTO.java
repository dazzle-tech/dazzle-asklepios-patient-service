package com.dazzle.asklepios.service.dto.dentalChart;

import jakarta.validation.constraints.Size;

import java.io.Serializable;

/** Intra/extra-oral examination findings of one dental chart (one visit). */
public record OralFindingsUpdateDTO(
        @Size(max = 4000) String intraOralFindings,
        @Size(max = 4000) String extraOralFindings
) implements Serializable {}
