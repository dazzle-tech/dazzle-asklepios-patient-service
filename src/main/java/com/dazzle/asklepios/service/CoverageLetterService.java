package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.ServiceClient;
import com.dazzle.asklepios.client.setup.dto.PayorDTO;
import com.dazzle.asklepios.client.setup.dto.ServiceSetupDTO;
import com.dazzle.asklepios.domain.CoverageLetter;
import com.dazzle.asklepios.domain.CoverageLetterCoveredService;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.enumeration.CoverageLetterStatus;
import com.dazzle.asklepios.domain.enumeration.PatientInsuranceSource;
import com.dazzle.asklepios.repository.CoverageLetterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterDTO;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterSaveDTO;
import com.dazzle.asklepios.service.helper.PayorHelper;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Coverage letters: instant contracts opened at registration when a patient is referred by another
 * hospital / payer. Each letter owns a coverage account ({@link PatientInsurance} with source
 * COVERAGE_LETTER) that the visit is billed on.
 */
@Service
@RequiredArgsConstructor
public class CoverageLetterService {

    private static final Logger LOG = LoggerFactory.getLogger(CoverageLetterService.class);
    private static final String ENTITY_NAME = "coverageLetter";
    private static final String ACCOUNT_COVERAGE_TYPE = "COVERAGE_LETTER";

    private final CoverageLetterRepository coverageLetterRepository;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final PatientRepository patientRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final CoverageLetterBillingService coverageLetterBillingService;
    private final PayorHelper payorHelper;
    private final ServiceClient serviceClient;

    @Transactional
    public CoverageLetterDTO create(CoverageLetterSaveDTO dto) {
        Patient patient = patientRepository.findById(dto.patientId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Patient not found with id " + dto.patientId(),
                        ENTITY_NAME,
                        "patient.notfound"
                ));
        validateDates(dto, true);
        String referralId = dto.referralId().trim();
        if (coverageLetterRepository.existsByPatient_IdAndPayorIdAndReferralIdIgnoreCaseAndStatus(
                patient.getId(), dto.payorId(), referralId, CoverageLetterStatus.ACTIVE)) {
            throw duplicateReferral();
        }
        PayorDTO payor = requireActivePayor(dto.payorId());

        PatientInsurance account = PatientInsurance.builder()
                .patient(patient)
                .source(PatientInsuranceSource.COVERAGE_LETTER)
                .coverageType(ACCOUNT_COVERAGE_TYPE)
                .isPrimary(Boolean.FALSE)
                .build();
        applyAccountTerms(account, dto, payor);
        account = patientInsuranceRepository.saveAndFlush(account);

        CoverageLetter letter = CoverageLetter.builder()
                .patient(patient)
                .coverageAccount(account)
                .status(CoverageLetterStatus.ACTIVE)
                .build();
        applyTerms(letter, dto, payor);

        CoverageLetter saved = coverageLetterRepository.saveAndFlush(letter);
        LOG.info(
                "[COVERAGE_LETTER] Created id={} patientId={} payorId={} referralId={} patientInsuranceId={}",
                saved.getId(),
                patient.getId(),
                saved.getPayorId(),
                saved.getReferralId(),
                account.getId()
        );
        return toDTO(saved);
    }

    @Transactional
    public CoverageLetterDTO update(Long id, CoverageLetterSaveDTO dto) {
        CoverageLetter letter = requireLetter(id);
        if (!letter.isActive()) {
            throw new BadRequestAlertException(
                    "A cancelled coverage letter cannot be edited.",
                    ENTITY_NAME,
                    "cancelled"
            );
        }
        if (!Objects.equals(letter.getPatientId(), dto.patientId())) {
            throw new BadRequestAlertException(
                    "The patient of a coverage letter cannot be changed.",
                    ENTITY_NAME,
                    "patient.immutable"
            );
        }
        validateDates(dto, false);

        String referralId = dto.referralId().trim();
        if (coverageLetterRepository.existsByPatient_IdAndPayorIdAndReferralIdIgnoreCaseAndStatusAndIdNot(
                letter.getPatientId(), dto.payorId(), referralId, CoverageLetterStatus.ACTIVE, letter.getId())) {
            throw duplicateReferral();
        }

        PatientInsurance account = letter.getCoverageAccount();
        boolean used = isUsed(account);
        if (used && !Objects.equals(letter.getPayorId(), dto.payorId())) {
            throw new BadRequestAlertException(
                    "The payer cannot be changed after the coverage letter was used on a visit.",
                    ENTITY_NAME,
                    "payor.immutable"
            );
        }

        PayorDTO payor = requireActivePayor(dto.payorId());
        applyAccountTerms(account, dto, payor);
        patientInsuranceRepository.save(account);
        applyTerms(letter, dto, payor);

        CoverageLetter saved = coverageLetterRepository.saveAndFlush(letter);
        LOG.info(
                "[COVERAGE_LETTER] Updated id={} payorId={} validFrom={} validTo={} copaymentPercent={} limit={} services={} used={}",
                saved.getId(),
                saved.getPayorId(),
                saved.getValidFrom(),
                saved.getValidTo(),
                saved.getCopaymentPercent(),
                saved.getCoverageLimit(),
                saved.coveredServiceIds(),
                used
        );
        return toDTO(saved);
    }

    /**
     * Stops the letter for new charges. Lines already billed keep their payer share; anything
     * billed afterwards on the letter is charged to the patient.
     */
    @Transactional
    public CoverageLetterDTO cancel(Long id) {
        CoverageLetter letter = requireLetter(id);
        if (letter.isActive()) {
            letter.setStatus(CoverageLetterStatus.CANCELLED);
            coverageLetterRepository.saveAndFlush(letter);
            LOG.info("[COVERAGE_LETTER] Cancelled id={}", id);
        }
        return toDTO(letter);
    }

    @Transactional(readOnly = true)
    public CoverageLetterDTO get(Long id) {
        return toDTO(requireLetter(id));
    }

    @Transactional(readOnly = true)
    public Page<CoverageLetterDTO> findByPatient(Long patientId, Pageable pageable) {
        return coverageLetterRepository.findByPatient_Id(patientId, pageable).map(this::toDTO);
    }

    /** Active letters of the patient that are valid on the date (today when empty). */
    @Transactional(readOnly = true)
    public List<CoverageLetterDTO> findUsable(Long patientId, LocalDate date) {
        LocalDate day = date == null ? LocalDate.now() : date;
        return coverageLetterRepository
                .findByPatient_IdAndStatusAndValidFromLessThanEqualAndValidToGreaterThanEqualOrderByValidToAsc(
                        patientId,
                        CoverageLetterStatus.ACTIVE,
                        day,
                        day
                )
                .stream()
                .map(this::toDTO)
                .toList();
    }

    @Transactional(readOnly = true)
    public CoverageLetter requireLetter(Long id) {
        return coverageLetterRepository.findWithServicesById(id)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Coverage letter not found with id " + id,
                        ENTITY_NAME,
                        "notfound"
                ));
    }

    /**
     * The coverage account carries what payer pricing and payer invoices read: the payer, the
     * referral as reference number and the validity. Coverage rules stay on the letter.
     */
    private static void applyAccountTerms(PatientInsurance account, CoverageLetterSaveDTO dto, PayorDTO payor) {
        account.setPayorId(payor.id());
        account.setPayerName(payor.name());
        account.setPolicyNumber(dto.referralId().trim());
        account.setPolicyHolderName(dto.referralName().trim());
        account.setIssueDate(dto.validFrom());
        account.setBenefitStartDate(dto.validFrom());
        account.setBenefitEndDate(dto.validTo());
        // Insurance accounts need a future expiration; the letter's own dates decide coverage,
        // so the account stays open through the last valid day.
        account.setExpirationDate(dto.validTo().plusDays(1));
    }

    private void applyTerms(CoverageLetter letter, CoverageLetterSaveDTO dto, PayorDTO payor) {
        letter.setReferralId(dto.referralId().trim());
        letter.setReferralName(dto.referralName().trim());
        letter.setPayorId(payor.id());
        letter.setPayerName(payor.name());
        letter.setValidFrom(dto.validFrom());
        letter.setValidTo(dto.validTo());
        letter.setCopaymentPercent(dto.copaymentPercent());
        letter.setCoverageLimit(dto.coverageLimit());
        letter.setNotes(blankToNull(dto.notes()));
        letter.replaceCoveredServices(loadCoveredServices(dto.serviceIds()));
    }

    private List<CoverageLetterCoveredService> loadCoveredServices(List<Long> serviceIds) {
        List<Long> ids = serviceIds == null
                ? List.of()
                : serviceIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return List.of();
        }

        Map<Long, ServiceSetupDTO> services = serviceClient.getServicesByIds(ids).stream()
                .filter(service -> service != null && service.id() != null)
                .collect(Collectors.toMap(ServiceSetupDTO::id, Function.identity(), (left, right) -> left));

        LinkedHashSet<Long> missing = ids.stream()
                .filter(serviceId -> !services.containsKey(serviceId))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!missing.isEmpty()) {
            throw new BadRequestAlertException(
                    "Services not found: " + missing,
                    ENTITY_NAME,
                    "service.notfound"
            );
        }

        return ids.stream()
                .map(services::get)
                .map(service -> CoverageLetterCoveredService.builder()
                        .serviceId(service.id())
                        .serviceName(service.name())
                        .serviceCode(service.code())
                        .build())
                .toList();
    }

    private PayorDTO requireActivePayor(Long payorId) {
        PayorDTO payor = payorHelper.findPayor(payorId, null);
        if (payor == null || payor.id() == null) {
            throw new NotFoundAlertException("Payor not found: " + payorId, ENTITY_NAME, "payor.notfound");
        }
        if (Boolean.FALSE.equals(payor.isActive())) {
            throw new BadRequestAlertException("The selected payer is not active.", ENTITY_NAME, "payor.inactive");
        }
        return payor;
    }

    private void validateDates(CoverageLetterSaveDTO dto, boolean creating) {
        if (dto.validTo().isBefore(dto.validFrom())) {
            throw new BadRequestAlertException(
                    "Valid To must be on or after Valid From.",
                    ENTITY_NAME,
                    "validity.invalid"
            );
        }
        if (dto.validTo().isBefore(LocalDate.now())) {
            throw new BadRequestAlertException(
                    creating
                            ? "A coverage letter that already ended cannot be registered."
                            : "Valid To cannot be in the past.",
                    ENTITY_NAME,
                    "validity.expired"
            );
        }
    }

    private boolean isUsed(PatientInsurance account) {
        return account != null
                && account.getId() != null
                && !patientServiceAndProductRepository.findByPatientInsuranceId(account.getId()).isEmpty();
    }

    private BadRequestAlertException duplicateReferral() {
        return new BadRequestAlertException(
                "An active coverage letter with the same referral ID already exists for this payer.",
                ENTITY_NAME,
                "referralId.duplicate"
        );
    }

    private CoverageLetterDTO toDTO(CoverageLetter letter) {
        PatientInsurance account = letter.getCoverageAccount();
        return new CoverageLetterDTO(
                letter.getId(),
                letter.getPatientId(),
                letter.getPatientInsuranceId(),
                letter.getReferralId(),
                letter.getReferralName(),
                letter.getPayorId(),
                letter.getPayerName(),
                letter.getValidFrom(),
                letter.getValidTo(),
                letter.getCopaymentPercent(),
                letter.getCopaymentSource(),
                letter.getCoverageLimit(),
                coverageLetterBillingService.consumedCoverage(account, null),
                coverageLetterBillingService.remainingCoverage(letter),
                letter.getStatus(),
                coverageLetterBillingService.isInForce(letter, LocalDate.now()),
                letter.getNotes(),
                letter.getCoveredServices().stream()
                        .map(service -> new CoverageLetterDTO.CoveredServiceDTO(
                                service.getServiceId(),
                                service.getServiceName(),
                                service.getServiceCode()
                        ))
                        .toList(),
                letter.getCreatedBy(),
                letter.getCreatedDate()
        );
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
