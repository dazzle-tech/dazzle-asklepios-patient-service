package com.dazzle.asklepios.integration.partner;

/** Published when an existing patient's data is edited. Handled after the transaction commits. */
public record PatientUpdatedEvent(Long patientId) {
}
