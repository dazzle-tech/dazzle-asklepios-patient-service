package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.DischargeType;
import com.dazzle.asklepios.domain.enumeration.EncounterBillingStatus;
import com.dazzle.asklepios.domain.enumeration.EncounterCancellationReason;
import com.dazzle.asklepios.domain.enumeration.EncounterPriority;
import com.dazzle.asklepios.domain.enumeration.EncounterReason;
import com.dazzle.asklepios.domain.enumeration.EncounterStatus;
import com.dazzle.asklepios.domain.enumeration.EncounterType;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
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
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Entity
@Table(name = "patient_encounters")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PatientEncounter extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false)
    @JsonIgnoreProperties({"hibernateLazyInitializer", "handler", "encounters"})
    private Patient patient;

    @Column(
            name = "encounter_number",
            nullable = false,
            unique = true,
            length = 50,
            updatable = false,
            insertable = false
    )
    private String encounterNumber;

    @NotNull
    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @NotNull
    @Column(name = "department_id", nullable = false)
    private Long departmentId;

    @Column(name = "practitioner_id")
    private Long practitionerId;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "appointment_id", nullable = false)
    @JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
    private Appointment appointment;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "encounter_type", nullable = false, length = 50)
    private EncounterType encounterType;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "encounter_reason", nullable = false, length = 50)
    private EncounterReason encounterReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "follow_up_encounter_id")
    @JsonIgnoreProperties({
            "followUpEncounter",
            "patient",
            "appointment",
            "hibernateLazyInitializer",
            "handler"
    })
    private PatientEncounter followUpEncounter;

    /** Follow up episode this visit belongs to (set when a follow up setup applied). */
    @Column(name = "follow_up_episode_id")
    private Long followUpEpisodeId;

    /**
     * Number of this follow up in its episode (1 = first follow up). Null for a follow up outside the
     * Follow Up Setup rules (e.g. after the period): medically linked to the episode, billed as a regular visit.
     */
    @Column(name = "follow_up_number")
    private Integer followUpNumber;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 50)
    private EncounterPriority priorityLevel;

    @Column(name = "origin_type", length = 255)
    private String originType;

    @Column(name = "origin_name", length = 255)
    private String originName;

    @Column(name = "promotion_name", length = 255)
    private String promotionName;

    @Column(name = "promotion_code", length = 255)
    private String promotionCode;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    @Column(
            name = "department_daily_sequence_number",
            insertable = false,
            updatable = false
    )
    private Integer departmentDailySequenceNumber;

    @Column(name = "encounter_date", updatable = false)
    private LocalDate encounterDate;

    @NotNull
    @Column(name = "encounter_time", nullable = false, updatable = false)
    private LocalTime encounterTime;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private TreatmentStatus status;

    @Column(name = "chief_complaint", columnDefinition = "text")
    private String chiefComplaint;

    @Enumerated(EnumType.STRING)
    @Column(name = "discharge_type", length = 50)
    private DischargeType dischargeType;

    @Column(name = "discharge_at")
    private LocalDateTime dischargeAt;

    @Column(name = "started_by", length = 50)
    private String startedBy;

    @Column(name = "started_date")
    private Instant startedDate;

    @Column(name = "physical_examination_summery")
    private String physicalExaminationSummery;

    @Column(name = "completed_by", length = 50)
    private String completedBy;

    @Column(name = "completed_at")
    private Instant completedAt;

    /*
     * Cancellation
     */

    @Enumerated(EnumType.STRING)
    @Column(name = "cancellation_reason_type", length = 50)
    private EncounterCancellationReason cancellationReasonType;

    @Column(name = "cancellation_reason", columnDefinition = "text")
    private String cancellationReason;

    @Column(name = "cancelled_by", length = 50)
    private String cancelledBy;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    /*
     * Billing
     */

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "billing_status", nullable = false, length = 50)
    @Builder.Default
    private EncounterBillingStatus billingStatus = EncounterBillingStatus.OPEN;

    @Column(name = "financially_closed_at")
    private Instant financiallyClosedAt;

    @Column(name = "financially_closed_by", length = 50)
    private String financiallyClosedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "coverage_type", length = 50)
    private BillingCoverageType coverageType;

    @Column(name = "patient_insurance_id")
    private Long patientInsuranceId;

    @Column(name = "history_of_present_illness")
    private String historyOfPresentIllness;

    @Column(name = "investigation_not_performed_reason", columnDefinition = "text")
    private String investigationNotPerformedReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "encounter_status")
    private EncounterStatus encounterStatus = EncounterStatus.OPEN;

    @Column(name = "assigned_nurse_id")
    private Long assignedNurseId;


    @PrePersist
    @PreUpdate
    private void syncEncounterStatus() {

        if (status != null) {
            this.encounterStatus = computeEncounterStatus(status);
        }
    }

    private EncounterStatus computeEncounterStatus(TreatmentStatus status) {

        if (status == null) {
            return EncounterStatus.OPEN;
        }

        return switch (status) {

            case NEW,
                 PENDING_PAYMENT,
                 WAITING_TRIAGE ->
                    EncounterStatus.OPEN;

            case TRIAGE_STARTED,
                 ASSIGNED_TO_BED,
                 ONGOING ->
                    EncounterStatus.IN_PROGRESS;

            case COMPLETED,
                 CLOSED,
                 DISCHARGED ->
                    EncounterStatus.CLOSED;

            case CANCELLED ->
                    EncounterStatus.CANCELLED;

            default ->
                    EncounterStatus.IN_PROGRESS;
        };
    }

    /** The Follow Up Setup rules (consultation fee, patient share, approvals, claim) apply to this visit. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isUnderFollowUpRules() {
        return followUpEpisodeId != null && followUpNumber != null;
    }
}
