package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.CoverageLetter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.repository.CoverageLetterRepository;
import com.dazzle.asklepios.repository.PatientServiceAndProductRepository;
import com.dazzle.asklepios.service.dto.InsuranceSplit;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;

/**
 * Billing rules of a coverage letter (instant contract), applied on the letter's coverage account:
 * <ol>
 *     <li>In force while the letter is active and today is inside Valid From / Valid To.</li>
 *     <li>Service scope: when services are chosen, only those services are covered; anything else is cash.</li>
 *     <li>Patient copayment: the typed percentage wins; otherwise the payer coverage contract copayment.</li>
 *     <li>Coverage limit: the payer total over the whole letter never exceeds the limit; the excess
 *         moves to the patient.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class CoverageLetterBillingService {

    public static final String NOT_IN_COVERAGE_LETTER = "NOT_IN_COVERAGE_LETTER";
    public static final String COVERAGE_LETTER_NOT_IN_FORCE = "COVERAGE_LETTER_NOT_IN_FORCE";

    public static final String NOT_IN_COVERAGE_LETTER_WARNING_MESSAGE =
            "This item is not included in the patient's coverage letter services. "
                    + "If you continue, it will be charged as cash to the patient.";

    public static final String COVERAGE_LETTER_NOT_IN_FORCE_WARNING_MESSAGE =
            "The patient's coverage letter is not valid for this visit date or was cancelled. "
                    + "This item will be billed from the self-pay price list, "
                    + "or from setup if no self-pay price exists.";

    private static final Logger LOG = LoggerFactory.getLogger(CoverageLetterBillingService.class);
    private static final int MONEY_SCALE = 4;

    private final CoverageLetterRepository coverageLetterRepository;
    private final PatientServiceAndProductRepository patientServiceAndProductRepository;
    private final InsuranceCalculationService insuranceCalculationService;
    private final CoverageContractShareService coverageContractShareService;

    public static boolean isCoverageLetterAccount(PatientInsurance account) {
        return account != null && account.isCoverageLetterAccount();
    }

    @Transactional(readOnly = true)
    public Optional<CoverageLetter> findByAccount(PatientInsurance account) {
        if (!isCoverageLetterAccount(account) || account.getId() == null) {
            return Optional.empty();
        }
        return coverageLetterRepository.findByCoverageAccount_Id(account.getId());
    }

    @Transactional(readOnly = true)
    public Optional<CoverageLetter> findByAccountId(Long patientInsuranceId) {
        if (patientInsuranceId == null) {
            return Optional.empty();
        }
        return coverageLetterRepository.findByCoverageAccount_Id(patientInsuranceId);
    }

    /** In force today, like insurance eligibility: active and today inside Valid From / Valid To. */
    @Transactional(readOnly = true)
    public boolean isInForce(PatientInsurance account) {
        return findByAccount(account)
                .map(letter -> isInForce(letter, LocalDate.now()))
                .orElse(false);
    }

    public boolean isInForce(CoverageLetter letter, LocalDate date) {
        return letter != null && letter.isActive() && letter.isValidOn(date);
    }

    /** True when the letter covers the item (no service scope, or the item is one of the letter services). */
    public boolean covers(CoverageLetter letter, PatientServiceAndProduct item) {
        if (letter == null) {
            return false;
        }
        if (letter.coversAllServices()) {
            return true;
        }
        return item != null
                && item.getBillingItemType() == BillingItemTypes.SERVICE
                && item.getServiceId() != null
                && letter.coveredServiceIds().contains(item.getServiceId());
    }

    @Transactional(readOnly = true)
    public boolean covers(PatientInsurance account, PatientServiceAndProduct item) {
        return findByAccount(account)
                .map(letter -> covers(letter, item))
                .orElse(false);
    }

    /** Reason the item is cash on this letter, or null when the letter covers it. */
    @Transactional(readOnly = true)
    public String cashReason(PatientInsurance account, PatientServiceAndProduct item) {
        Optional<CoverageLetter> letter = findByAccount(account);
        if (letter.isEmpty() || !isInForce(letter.get(), LocalDate.now())) {
            return COVERAGE_LETTER_NOT_IN_FORCE;
        }
        return covers(letter.get(), item) ? null : NOT_IN_COVERAGE_LETTER;
    }

    public static String warningMessageFor(String reason) {
        return COVERAGE_LETTER_NOT_IN_FORCE.equals(reason)
                ? COVERAGE_LETTER_NOT_IN_FORCE_WARNING_MESSAGE
                : NOT_IN_COVERAGE_LETTER_WARNING_MESSAGE;
    }

    public static boolean isCoverageLetterReason(String reason) {
        return NOT_IN_COVERAGE_LETTER.equals(reason) || COVERAGE_LETTER_NOT_IN_FORCE.equals(reason);
    }

    /**
     * Patient / payer split of one line on the letter's coverage account.
     */
    @Transactional(readOnly = true)
    public InsuranceSplit calculateSplit(
            PatientInsurance account,
            PatientServiceAndProduct item,
            BigDecimal netAmount
    ) {
        BigDecimal net = money(netAmount);
        if (net.signum() <= 0) {
            return new InsuranceSplit(zero(), zero());
        }

        CoverageLetter letter = findByAccount(account).orElse(null);
        if (letter == null || !isInForce(letter, LocalDate.now())) {
            LOG.warn(
                    "[COVERAGE_LETTER] Letter not in force; billing as cash patientInsuranceId={} net={}",
                    account == null ? null : account.getId(),
                    net
            );
            return cashSplit(net);
        }

        if (!covers(letter, item)) {
            LOG.info(
                    "[COVERAGE_LETTER] Item outside the letter services; billing as cash letterId={} pspId={}",
                    letter.getId(),
                    item == null ? null : item.getId()
            );
            return cashSplit(net);
        }

        InsuranceSplit copaymentSplit = copaymentSplit(letter, account, item, net);
        InsuranceSplit limited = applyCoverageLimit(letter, account, item, copaymentSplit);

        LOG.info(
                "[COVERAGE_LETTER] Split letterId={} pspId={} copaymentSource={} net={} patientShare={} payerShare={}",
                letter.getId(),
                item == null ? null : item.getId(),
                letter.getCopaymentSource(),
                net,
                limited.patientShare(),
                limited.insuranceShare()
        );
        return limited;
    }

    /** Payer amount already used on the letter, without the given item. */
    @Transactional(readOnly = true)
    public BigDecimal consumedCoverage(PatientInsurance account, Long excludeItemId) {
        if (account == null || account.getId() == null) {
            return zero();
        }

        BigDecimal consumed = zero();
        for (PatientServiceAndProduct line : patientServiceAndProductRepository.findByPatientInsuranceId(account.getId())) {
            if (line == null
                    || Objects.equals(line.getId(), excludeItemId)
                    || Boolean.TRUE.equals(line.getIsExempted())
                    || line.isUncoveredCashItem()
                    || line.getPaymentStatus() == PaymentStatus.CANCELLED) {
                continue;
            }
            consumed = consumed.add(money(line.getInsuranceShareAmount()));
        }
        return money(consumed);
    }

    /** Payer amount still available on the letter; null when the letter has no limit. */
    @Transactional(readOnly = true)
    public BigDecimal remainingCoverage(CoverageLetter letter) {
        if (letter == null || letter.getCoverageLimit() == null) {
            return null;
        }
        BigDecimal remaining = money(letter.getCoverageLimit())
                .subtract(consumedCoverage(letter.getCoverageAccount(), null));
        return money(remaining.max(BigDecimal.ZERO));
    }

    private InsuranceSplit copaymentSplit(
            CoverageLetter letter,
            PatientInsurance account,
            PatientServiceAndProduct item,
            BigDecimal net
    ) {
        if (letter.getCopaymentPercent() != null) {
            return insuranceCalculationService.calculateSplit(net, letter.getCopaymentPercent(), null);
        }

        Optional<InsuranceSplit> contractSplit =
                coverageContractShareService.calculateSplit(account, item, net);
        if (contractSplit.isPresent()) {
            return contractSplit.get();
        }

        LOG.info(
                "[COVERAGE_LETTER] No copayment percentage and no matching payer contract; "
                        + "payer covers the full line letterId={} payorId={}",
                letter.getId(),
                letter.getPayorId()
        );
        return new InsuranceSplit(zero(), net);
    }

    private InsuranceSplit applyCoverageLimit(
            CoverageLetter letter,
            PatientInsurance account,
            PatientServiceAndProduct item,
            InsuranceSplit split
    ) {
        if (letter.getCoverageLimit() == null) {
            return split;
        }

        BigDecimal remaining = money(letter.getCoverageLimit())
                .subtract(consumedCoverage(account, item == null ? null : item.getId()))
                .max(BigDecimal.ZERO);
        BigDecimal payerShare = money(split.insuranceShare());
        if (payerShare.compareTo(remaining) <= 0) {
            return split;
        }

        BigDecimal cappedPayer = money(remaining);
        BigDecimal excess = payerShare.subtract(cappedPayer);
        LOG.info(
                "[COVERAGE_LETTER] Coverage limit reached letterId={} limit={} remaining={} movedToPatient={}",
                letter.getId(),
                letter.getCoverageLimit(),
                remaining,
                excess
        );
        return new InsuranceSplit(
                money(split.patientShare().add(excess)),
                cappedPayer
        );
    }

    private static InsuranceSplit cashSplit(BigDecimal net) {
        return new InsuranceSplit(net, zero());
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal value) {
        if (value == null) {
            return zero();
        }
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
