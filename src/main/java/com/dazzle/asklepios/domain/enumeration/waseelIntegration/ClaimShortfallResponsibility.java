package com.dazzle.asklepios.domain.enumeration.waseelIntegration;

/** Who carries the part of a claim item the payer did not approve. */
public enum ClaimShortfallResponsibility {
    /** Becomes patient debt on the patient invoice of the visit. */
    PATIENT,
    /** Written off by the hospital. */
    HOSPITAL
}
