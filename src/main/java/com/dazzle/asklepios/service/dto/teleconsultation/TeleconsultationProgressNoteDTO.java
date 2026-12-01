package com.dazzle.asklepios.service.dto.teleconsultation;

import jakarta.validation.constraints.NotBlank;

public record TeleconsultationProgressNoteDTO(@NotBlank String note) {
}
