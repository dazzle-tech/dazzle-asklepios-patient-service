package com.dazzle.asklepios.web.rest.vm.teleconsultation;

import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.TeleconsultationRequest;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationPriority;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import java.time.Instant;

public record TeleconsultationRequestVM(
        Long id,
        Long patientId,
        String patientName,
        String patientMrn,
        Long facilityId,
        Long departmentId,
        String departmentName,
        String chiefComplaint,
        TeleconsultationPriority priority,
        TeleconsultationRequestStatus status,
        Long appointmentId,
        Long encounterId,
        String encounterNumber,
        TreatmentStatus visitStatus,
        String progressNote,
        Instant requestedAt,
        String requestedBy,
        Instant acceptedAt,
        String acceptedBy,
        Instant rejectedAt,
        String rejectedBy,
        String rejectionReason,
        Instant cancelledAt,
        String cancelledBy,
        String cancellationReason,
        Instant callStartedAt,
        String callStartedBy,
        Instant callEndedAt,
        String callEndedBy,
        Instant patientJoinedAt,
        boolean patientInCall,
        Instant completedAt,
        String completedBy
) {
    public static TeleconsultationRequestVM of(
            TeleconsultationRequest request,
            TreatmentStatus visitStatus,
            String encounterNumber,
            String departmentName
    ) {
        Patient patient = request.getPatient();
        String patientName = patient == null
                ? null
                : ((patient.getFirstName() == null ? "" : patient.getFirstName()) + " "
                + (patient.getLastName() == null ? "" : patient.getLastName())).trim();
        return new TeleconsultationRequestVM(
                request.getId(),
                patient == null ? null : patient.getId(),
                patientName,
                patient == null ? null : patient.getMedicalRecordNumber(),
                request.getFacilityId(),
                request.getDepartmentId(),
                departmentName,
                request.getChiefComplaint(),
                request.getPriority(),
                request.getStatus(),
                request.getAppointmentId(),
                request.getEncounterId(),
                encounterNumber,
                visitStatus,
                request.getProgressNote(),
                request.getRequestedAt(),
                request.getRequestedBy(),
                request.getAcceptedAt(),
                request.getAcceptedBy(),
                request.getRejectedAt(),
                request.getRejectedBy(),
                request.getRejectionReason(),
                request.getCancelledAt(),
                request.getCancelledBy(),
                request.getCancellationReason(),
                request.getCallStartedAt(),
                request.getCallStartedBy(),
                request.getCallEndedAt(),
                request.getCallEndedBy(),
                request.getPatientJoinedAt(),
                request.isPatientInCall(),
                request.getCompletedAt(),
                request.getCompletedBy()
        );
    }
}
