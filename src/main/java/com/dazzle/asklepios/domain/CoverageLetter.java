package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.CoverageLetterCopaymentSource;
import com.dazzle.asklepios.domain.enumeration.CoverageLetterStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Instant contract between the hospital and a referring payer: the patient arrives with a
 * referral (coverage letter) and the payer covers the visits inside the validity window,
 * by the copayment, the total coverage limit and, optionally, a service scope.
 *
 * <p>Billing runs on the coverage account of the letter ({@link #coverageAccount}), so payer
 * pricing, responsibilities and payer invoices reuse the insurance pipeline unchanged.
 */
@Entity
@Table(name = "coverage_letters")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CoverageLetter extends AbstractAuditingEntity<Long> {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id", nullable = false)
    @JsonIgnore
    private Patient patient;

    @NotNull
    @OneToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_insurance_id", nullable = false, unique = true)
    @JsonIgnore
    private PatientInsurance coverageAccount;

    @NotNull
    @Column(name = "referral_id", nullable = false, length = 100)
    private String referralId;

    @NotNull
    @Column(name = "referral_name", nullable = false, length = 255)
    private String referralName;

    @NotNull
    @Column(name = "payor_id", nullable = false)
    private Long payorId;

    @Column(name = "payer_name", length = 255)
    private String payerName;

    @NotNull
    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    @NotNull
    @Column(name = "valid_to", nullable = false)
    private LocalDate validTo;

    /** Patient copayment percent; null means the payer coverage contract copayment applies. */
    @Column(name = "copayment_percent", precision = 7, scale = 4)
    private BigDecimal copaymentPercent;

    /** Total amount the payer covers over the whole letter; null means unlimited. */
    @Column(name = "coverage_limit", precision = 19, scale = 4)
    private BigDecimal coverageLimit;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private CoverageLetterStatus status = CoverageLetterStatus.ACTIVE;

    @OneToMany(mappedBy = "coverageLetter", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<CoverageLetterCoveredService> coveredServices = new ArrayList<>();

    public Long getPatientId() {
        return patient == null ? null : patient.getId();
    }

    public Long getPatientInsuranceId() {
        return coverageAccount == null ? null : coverageAccount.getId();
    }

    public CoverageLetterCopaymentSource getCopaymentSource() {
        return copaymentPercent != null
                ? CoverageLetterCopaymentSource.PERCENTAGE
                : CoverageLetterCopaymentSource.CONTRACT;
    }

    public boolean isActive() {
        return status == CoverageLetterStatus.ACTIVE;
    }

    public boolean isValidOn(LocalDate date) {
        return date != null
                && validFrom != null
                && validTo != null
                && !date.isBefore(validFrom)
                && !date.isAfter(validTo);
    }

    /** True when no service scope was chosen, so the letter covers every service. */
    public boolean coversAllServices() {
        return coveredServices == null || coveredServices.isEmpty();
    }

    public Set<Long> coveredServiceIds() {
        if (coveredServices == null) {
            return Set.of();
        }
        return coveredServices.stream()
                .map(CoverageLetterCoveredService::getServiceId)
                .collect(Collectors.toUnmodifiableSet());
    }

    public void replaceCoveredServices(List<CoverageLetterCoveredService> services) {
        coveredServices.clear();
        if (services == null) {
            return;
        }
        services.forEach(service -> {
            service.setCoverageLetter(this);
            coveredServices.add(service);
        });
    }
}
