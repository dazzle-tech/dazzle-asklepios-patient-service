package com.dazzle.asklepios.domain.enumeration;

/**
 * Where a patient coverage account comes from. COVERAGE_LETTER accounts are created and
 * owned by a coverage letter; they are not shown or edited as regular insurances.
 */
public enum PatientInsuranceSource {
    STANDARD,
    COVERAGE_LETTER
}
