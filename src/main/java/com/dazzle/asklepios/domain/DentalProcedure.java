package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.converter.ToothNumberListConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "dental_procedure")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DentalProcedure extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false)
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "encounter_id", nullable = false)
    private PatientEncounter encounter;

    @Convert(converter = ToothNumberListConverter.class)
    // Empty (stored as null) when the procedure is for all teeth.
    @Column(name = "tooth_number", columnDefinition = "TEXT")
    @Builder.Default
    private List<String> toothNumbers = new ArrayList<>();

    // Null when the procedure is for all teeth.
    @Column(name = "surface")
    private String surface;

    @Column(name = "anesthesia_used")
    private String anesthesiaUsed;

    @Column(name = "dose", precision = 10, scale = 2)
    private BigDecimal dose;

    @Column(name = "unit")
    private String unit;

    @Column(name = "filling_material")
    private String fillingMaterial;

    @NotNull
    @Column(name = "procedure_id", nullable = false)
    private Long procedureId;

    @Column(name = "service_id")
    private Long serviceId;

    @Column(name = "cdt_code_id")
    private Long cdtCodeId;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "informed_consent_obtained", nullable = false)
    @Builder.Default
    private boolean informedConsentObtained = false;

    @Column(name = "treatment_outcome", columnDefinition = "TEXT")
    private String treatmentOutcome;

    @Column(name = "is_cancelled", nullable = false)
    private boolean cancelled = false;

    @Column(name = "cancelled_date")
    private Instant cancelledDate;

    @Column(name = "cancelled_by")
    private String cancelledBy;

    @Column(name = "cancellation_reason", columnDefinition = "TEXT")
    private String cancellationReason;

    /**
     * Response only (not stored): true when a billing line of this procedure
     * waits for pre-authorization, so the screen can show the alert.
     * Java {@code transient}, not JPA {@code @Transient}: the Hibernate Jackson module
     * drops {@code @Transient} fields from the JSON, so the screen would never see it.
     */
    private transient boolean preAuthorizationPending;

    /** Response only (not stored): the insurance state of each tooth, from its billing line. */
    @Builder.Default
    private transient List<DentalToothApproval> toothApprovals = new ArrayList<>();
}

