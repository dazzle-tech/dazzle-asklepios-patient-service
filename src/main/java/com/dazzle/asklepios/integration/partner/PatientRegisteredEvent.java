package com.dazzle.asklepios.integration.partner;

/** Published when a new (named) patient is saved. Handled after the transaction commits. */
public record PatientRegisteredEvent(Long patientId) {
}
