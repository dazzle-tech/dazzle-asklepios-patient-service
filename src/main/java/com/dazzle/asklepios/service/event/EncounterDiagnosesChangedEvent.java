package com.dazzle.asklepios.service.event;

/**
 * A diagnosis of the visit was added, changed or removed. Contract pre-approval can depend
 * on the visit diagnoses, so the visit lines are checked again after the change commits.
 */
public record EncounterDiagnosesChangedEvent(Long encounterId) {
}
