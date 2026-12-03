package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.repository.PatientDocumentRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.service.dto.PatientNationalityResponse;
import com.dazzle.asklepios.service.helper.CountryHelper;
import com.dazzle.asklepios.util.EnumLabels;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * The nationality printed for a patient: the one on the profile, otherwise the issuing country of the patient's
 * identity document (the primary one first).
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PatientNationalityService {

    private static final String PROFILE = "PROFILE";
    private static final String DOCUMENT = "DOCUMENT";

    private final PatientRepository patientRepository;
    private final PatientDocumentRepository patientDocumentRepository;
    private final CountryHelper countryHelper;

    public PatientNationalityResponse nationality(Long patientId) {
        String profileNationality = patientRepository.findById(patientId)
                .map(Patient::getNationality)
                .map(EnumLabels::label)
                .orElse(null);
        if (profileNationality != null) {
            return new PatientNationalityResponse(profileNationality, PROFILE);
        }
        return patientDocumentRepository.findByPatient_IdOrderByIsPrimaryDescIdAsc(patientId).stream()
                .map(PatientDocument::getCountryId)
                .filter(Objects::nonNull)
                .findFirst()
                .map(this::countryLabel)
                .map(country -> new PatientNationalityResponse(country, DOCUMENT))
                .orElse(PatientNationalityResponse.NONE);
    }

    /** Null when the country cannot be read, so the caller still gets an answer. */
    private String countryLabel(Long countryId) {
        try {
            return EnumLabels.label(countryHelper.getCountryName(countryId).name());
        } catch (RuntimeException ex) {
            log.warn("[PATIENT_NATIONALITY] Country not read countryId={}", countryId, ex);
            return null;
        }
    }
}
