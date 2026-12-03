package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.dto.NphiesPayerDTO;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.repository.FinancialDocumentRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.service.dto.InsurancePayerCompanyResponse;
import com.dazzle.asklepios.service.helper.NphiesPayerHelper;
import com.dazzle.asklepios.util.EnumLabels;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The insurance company of a visit, read from the NPHIES payer setup of the patient's insurance. Used by the
 * insurance invoice print and the ZATCA tax invoice, so both show the same name, VAT number and address.
 * When the payer setup cannot be read, the company is empty rather than failing the caller.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InsurancePayerCompanyService {

    private final FinancialDocumentRepository financialDocumentRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final NphiesPayerHelper nphiesPayerHelper;

    /** The insurance company of the invoice's visit. */
    public Optional<InsurancePayerCompanyResponse> forInvoice(Long financialDocumentId) {
        return financialDocumentRepository.findById(financialDocumentId)
                .map(FinancialDocument::getEncounterId)
                .flatMap(encounterId -> forPatientInsurance(null, encounterId));
    }

    /**
     * @param patientInsuranceId the insurance to read; when null, the insurance of the encounter is used
     */
    public Optional<InsurancePayerCompanyResponse> forPatientInsurance(Long patientInsuranceId, Long encounterId) {
        Long insuranceId = patientInsuranceId != null
                ? patientInsuranceId
                : Optional.ofNullable(encounterId)
                        .flatMap(patientEncounterRepository::findById)
                        .map(PatientEncounter::getPatientInsuranceId)
                        .orElse(null);
        return Optional.ofNullable(insuranceId)
                .flatMap(patientInsuranceRepository::findById)
                .map(this::company);
    }

    private InsurancePayerCompanyResponse company(PatientInsurance insurance) {
        NphiesPayerDTO payer = nphiesPayer(insurance.getPayerNphiesId());
        if (payer == null) {
            return new InsurancePayerCompanyResponse(
                    insurance.getPayerNphiesId(), insurance.getPayerName(), null, null, null, null, null, null, null, List.of());
        }
        String country = EnumLabels.label(payer.countryName());
        String cityAndPostalCode = Stream.of(blankToNull(payer.cityName()), blankToNull(payer.postalCode()))
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));
        return new InsurancePayerCompanyResponse(
                payer.nphiesId(),
                insurance.getPayerName() != null ? insurance.getPayerName() : payer.nameEn(),
                blankToNull(payer.nameAr()),
                blankToNull(payer.vatRegistrationNo()),
                blankToNull(payer.commercialRegistrationNo()),
                blankToNull(payer.headOfficeAddress()),
                blankToNull(payer.cityName()),
                blankToNull(payer.postalCode()),
                country,
                Stream.of(
                                blankToNull(payer.headOfficeAddress()),
                                blankToNull(cityAndPostalCode),
                                country,
                                labelled("Tel", payer.phone()),
                                labelled("Email", payer.email())
                        )
                        .filter(Objects::nonNull)
                        .toList()
        );
    }

    private NphiesPayerDTO nphiesPayer(String payerNphiesId) {
        try {
            return nphiesPayerHelper.findByNphiesId(payerNphiesId);
        } catch (RuntimeException ex) {
            log.warn("[PAYER_COMPANY] Payer setup not read payerNphiesId={}", payerNphiesId, ex);
            return null;
        }
    }

    private static String labelled(String label, String value) {
        String text = blankToNull(value);
        return text == null ? null : label + ": " + text;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
