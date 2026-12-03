package com.dazzle.asklepios.web.rest.vm.appointment;

import java.util.List;

/**
 * One visit created by the diagnostic walk-in flow (one per test type: LAB or RAD).
 */
public record DiagnosticWalkInVisitVM(
        String visitType,
        Long departmentId,
        String departmentName,
        Long appointmentId,
        Long encounterId,
        String encounterNumber,
        Long orderId,
        String orderNumber,
        List<Long> testIds
) {
}
