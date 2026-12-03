package com.dazzle.asklepios.service.dto.teleconsultation;

import jakarta.validation.constraints.NotBlank;

public record TeleconsultationReasonDTO(@NotBlank String reason) {
}
