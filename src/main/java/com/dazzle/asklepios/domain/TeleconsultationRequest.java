package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.TeleconsultationPriority;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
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
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "teleconsultation_request")
@Getter
@Setter
public class TeleconsultationRequest extends AbstractAuditingEntity<Long> {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false)
    private Patient patient;

    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Column(name = "department_id", nullable = false)
    private Long departmentId;

    @Column(name = "chief_complaint", nullable = false, columnDefinition = "text")
    private String chiefComplaint;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 20)
    private TeleconsultationPriority priority = TeleconsultationPriority.NORMAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TeleconsultationRequestStatus status = TeleconsultationRequestStatus.REQUESTED;

    @Column(name = "appointment_id")
    private Long appointmentId;

    @Column(name = "encounter_id")
    private Long encounterId;

    @Column(name = "progress_note", columnDefinition = "text")
    private String progressNote;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "requested_by", nullable = false, length = 50)
    private String requestedBy;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "accepted_by", length = 50)
    private String acceptedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "rejected_by", length = 50)
    private String rejectedBy;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancelled_by", length = 50)
    private String cancelledBy;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Column(name = "call_started_at")
    private Instant callStartedAt;

    @Column(name = "call_started_by", length = 50)
    private String callStartedBy;

    @Column(name = "call_ended_at")
    private Instant callEndedAt;

    @Column(name = "call_ended_by", length = 50)
    private String callEndedBy;

    @Column(name = "patient_joined_at")
    private Instant patientJoinedAt;

    @Column(name = "patient_in_call", nullable = false)
    private boolean patientInCall = false;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "completed_by", length = 50)
    private String completedBy;
}
