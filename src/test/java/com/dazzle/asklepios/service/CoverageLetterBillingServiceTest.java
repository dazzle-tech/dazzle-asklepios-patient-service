package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.CoverageLetter;
import com.dazzle.asklepios.domain.CoverageLetterCoveredService;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.CoverageLetterStatus;
import com.dazzle.asklepios.domain.enumeration.CoverageStatus;
import com.dazzle.asklepios.domain.enumeration.PatientInsuranceSource;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.repository.CoverageLetterRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.InsuranceSplit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CoverageLetterBillingServiceTest {

    private static final long ACCOUNT_ID = 50L;
    private static final long COVERED_SERVICE_ID = 7L;

    @Mock
    private CoverageLetterRepository coverageLetterRepository;
    @Mock
    private PatientServiceAndProductRepository patientServiceAndProductRepository;
    @Mock
    private CoverageContractShareService coverageContractShareService;

    private CoverageLetterBillingService service;
    private PatientInsurance account;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new CoverageLetterBillingService(
                coverageLetterRepository,
                patientServiceAndProductRepository,
                new InsuranceCalculationServiceImpl(),
                coverageContractShareService
        );
        account = PatientInsurance.builder()
                .id(ACCOUNT_ID)
                .source(PatientInsuranceSource.COVERAGE_LETTER)
                .build();
        when(patientServiceAndProductRepository.findByPatientInsuranceId(ACCOUNT_ID)).thenReturn(List.of());
    }

    @Test
    void manualCopaymentPercentSplitsTheLine() {
        givenLetter(letter(new BigDecimal("20"), null));

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, COVERED_SERVICE_ID), new BigDecimal("100"));

        assertThat(split.patientShare()).isEqualByComparingTo("20");
        assertThat(split.insuranceShare()).isEqualByComparingTo("80");
        verify(coverageContractShareService, never()).calculateSplit(any(), any(), any());
    }

    @Test
    void emptyPercentTakesThePayerContractCopayment() {
        givenLetter(letter(null, null));
        when(coverageContractShareService.calculateSplit(any(), any(), any()))
                .thenReturn(Optional.of(new InsuranceSplit(new BigDecimal("30"), new BigDecimal("70"))));

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, COVERED_SERVICE_ID), new BigDecimal("100"));

        assertThat(split.patientShare()).isEqualByComparingTo("30");
        assertThat(split.insuranceShare()).isEqualByComparingTo("70");
    }

    @Test
    void noPercentAndNoContractMeansThePayerCoversTheLine() {
        givenLetter(letter(null, null));
        when(coverageContractShareService.calculateSplit(any(), any(), any())).thenReturn(Optional.empty());

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, COVERED_SERVICE_ID), new BigDecimal("100"));

        assertThat(split.patientShare()).isEqualByComparingTo("0");
        assertThat(split.insuranceShare()).isEqualByComparingTo("100");
    }

    @Test
    void serviceOutsideTheLetterScopeIsCash() {
        CoverageLetter letter = letter(new BigDecimal("10"), null);
        letter.replaceCoveredServices(List.of(CoverageLetterCoveredService.builder().serviceId(COVERED_SERVICE_ID).build()));
        givenLetter(letter);

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, 99L), new BigDecimal("100"));

        assertThat(split.patientShare()).isEqualByComparingTo("100");
        assertThat(split.insuranceShare()).isEqualByComparingTo("0");
        assertThat(service.cashReason(account, serviceItem(1L, 99L)))
                .isEqualTo(CoverageLetterBillingService.NOT_IN_COVERAGE_LETTER);
        assertThat(service.cashReason(account, serviceItem(1L, COVERED_SERVICE_ID))).isNull();
    }

    @Test
    void coverageLimitMovesTheExcessToThePatient() {
        givenLetter(letter(BigDecimal.ZERO, new BigDecimal("150")));
        PatientServiceAndProduct earlier = serviceItem(2L, COVERED_SERVICE_ID);
        earlier.setInsuranceShareAmount(new BigDecimal("120"));
        earlier.setPaymentStatus(PaymentStatus.PENDING);
        when(patientServiceAndProductRepository.findByPatientInsuranceId(ACCOUNT_ID)).thenReturn(List.of(earlier));

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, COVERED_SERVICE_ID), new BigDecimal("100"));

        assertThat(split.insuranceShare()).isEqualByComparingTo("30");
        assertThat(split.patientShare()).isEqualByComparingTo("70");
    }

    @Test
    void cancelledOrExpiredLetterIsCash() {
        CoverageLetter cancelled = letter(new BigDecimal("10"), null);
        cancelled.setStatus(CoverageLetterStatus.CANCELLED);
        givenLetter(cancelled);

        InsuranceSplit split = service.calculateSplit(account, serviceItem(1L, COVERED_SERVICE_ID), new BigDecimal("100"));
        assertThat(split.patientShare()).isEqualByComparingTo("100");
        assertThat(service.isInForce(account)).isFalse();

        CoverageLetter expired = letter(new BigDecimal("10"), null);
        expired.setValidFrom(LocalDate.now().minusDays(10));
        expired.setValidTo(LocalDate.now().minusDays(1));
        givenLetter(expired);
        assertThat(service.isInForce(account)).isFalse();
        assertThat(service.cashReason(account, serviceItem(1L, COVERED_SERVICE_ID)))
                .isEqualTo(CoverageLetterBillingService.COVERAGE_LETTER_NOT_IN_FORCE);
    }

    private void givenLetter(CoverageLetter letter) {
        when(coverageLetterRepository.findByCoverageAccount_Id(ACCOUNT_ID)).thenReturn(Optional.of(letter));
    }

    private CoverageLetter letter(BigDecimal copaymentPercent, BigDecimal coverageLimit) {
        return CoverageLetter.builder()
                .id(1L)
                .coverageAccount(account)
                .payorId(3L)
                .referralId("REF-1")
                .referralName("Referring Hospital")
                .validFrom(LocalDate.now().minusDays(1))
                .validTo(LocalDate.now().plusDays(5))
                .copaymentPercent(copaymentPercent)
                .coverageLimit(coverageLimit)
                .status(CoverageLetterStatus.ACTIVE)
                .build();
    }

    private PatientServiceAndProduct serviceItem(Long id, Long serviceId) {
        return PatientServiceAndProduct.builder()
                .id(id)
                .billingItemType(BillingItemTypes.SERVICE)
                .serviceId(serviceId)
                .patientInsuranceId(ACCOUNT_ID)
                .coverageStatus(CoverageStatus.COVERED)
                .isExempted(Boolean.FALSE)
                .build();
    }
}
