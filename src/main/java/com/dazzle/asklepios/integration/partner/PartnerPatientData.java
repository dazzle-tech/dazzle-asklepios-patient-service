package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.domain.Address;
import com.dazzle.asklepios.domain.NextOfKin;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;

import java.util.List;

/**
 * Everything one message is built from, loaded in one place by the sender.
 *
 * @param primaryDocument the primary document, or null
 * @param documents       all documents, primary first
 * @param currentAddress  the current address, or null
 * @param nextOfKin       relatives, possibly empty
 */
public record PartnerPatientData(
        Patient patient,
        PatientDocument primaryDocument,
        List<PatientDocument> documents,
        Address currentAddress,
        List<NextOfKin> nextOfKin
) {
    public PartnerPatientData {
        documents = documents == null ? List.of() : documents;
        nextOfKin = nextOfKin == null ? List.of() : nextOfKin;
    }
}
