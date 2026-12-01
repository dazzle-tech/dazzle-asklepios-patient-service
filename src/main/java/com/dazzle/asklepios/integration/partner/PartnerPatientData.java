package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.Address;
import com.dazzle.asklepios.domain.NextOfKin;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.domain.PatientInsurance;

import java.util.List;

/**
 * Everything one message is built from, loaded in one place by the sender.
 *
 * @param primaryDocument the primary document, or null
 * @param documents       all documents, primary first
 * @param currentAddress  the current address, or null
 * @param nextOfKin       relatives, possibly empty
 * @param insurances      the patient's insurance policies, primary first, possibly empty
 */
public record PartnerPatientData(
        Patient patient,
        PatientDocument primaryDocument,
        List<PatientDocument> documents,
        Address currentAddress,
        List<NextOfKin> nextOfKin,
        List<PatientInsurance> insurances
) {
    public PartnerPatientData {
        documents = documents == null ? List.of() : documents;
        nextOfKin = nextOfKin == null ? List.of() : nextOfKin;
        insurances = insurances == null ? List.of() : insurances;
    }

    /** Without insurance details (kept for callers that do not load them). */
    public PartnerPatientData(Patient patient, PatientDocument primaryDocument, List<PatientDocument> documents,
                              Address currentAddress, List<NextOfKin> nextOfKin) {
        this(patient, primaryDocument, documents, currentAddress, nextOfKin, List.of());
    }
}
