package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.domain.PatientEncounter;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

/**
 * Notices when a visit is closed - completed, discharged, or closed again after an amendment - so its JSON
 * can be written to the patient's folder. Kept out of the encounter services on purpose: they stay unchanged.
 */
@Aspect
@Component
public class EncounterClosedAspect {

    private final EncounterExportWriter writer;

    public EncounterClosedAspect(EncounterExportWriter writer) {
        this.writer = writer;
    }

    @AfterReturning(
            pointcut = "execution(* com.dazzle.asklepios.service.PatientEncounterService.completeEncounter(..))"
                    + " || execution(* com.dazzle.asklepios.service.PatientEncounterService.dischargeEncounter(..))",
            returning = "result")
    public void closed(Object result) {
        if (result instanceof PatientEncounter encounter) {
            writer.visitClosed(encounter.getId());
        }
    }

    @AfterReturning("execution(* com.dazzle.asklepios.service.EncounterAmendmentService.finishAmendment(Long, Long))"
            + " && args(encounterId, sessionId)")
    public void amendmentFinished(Long encounterId, Long sessionId) {
        writer.visitClosed(encounterId);
    }
}
