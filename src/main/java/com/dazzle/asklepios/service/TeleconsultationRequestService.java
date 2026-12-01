package com.dazzle.asklepios.service;

import com.dazzle.asklepios.client.setup.FacilityClient;
import com.dazzle.asklepios.client.setup.dto.DepartmentDTO;
import com.dazzle.asklepios.client.setup.dto.FacilityDTO;
import com.dazzle.asklepios.domain.Appointment;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.TeleconsultationCallLog;
import com.dazzle.asklepios.domain.TeleconsultationRequest;
import com.dazzle.asklepios.domain.enumeration.AppointmentStatus;
import com.dazzle.asklepios.domain.enumeration.BookingMode;
import com.dazzle.asklepios.domain.enumeration.EncounterPriority;
import com.dazzle.asklepios.domain.enumeration.EncounterReason;
import com.dazzle.asklepios.client.notification.dto.NotificationResolvedRecipientDTO;
import com.dazzle.asklepios.domain.enumeration.notification.NotificationCode;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationPriority;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
import com.dazzle.asklepios.domain.enumeration.TemplateType;
import com.dazzle.asklepios.domain.enumeration.TreatmentStatus;
import com.dazzle.asklepios.repository.AppointmentRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientRepository;
import com.dazzle.asklepios.repository.TeleconsultationCallLogRepository;
import com.dazzle.asklepios.repository.TeleconsultationRequestRepository;
import com.dazzle.asklepios.security.AuthoritiesConstants;
import com.dazzle.asklepios.security.SecurityUtils;
import com.dazzle.asklepios.service.dto.patientEncounter.PatientEncounterCreateDTO;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationProgressNoteDTO;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationReasonDTO;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationRequestCreateDTO;
import com.dazzle.asklepios.service.helper.DepartmentHelper;
import com.dazzle.asklepios.service.helper.NotificationHelper;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import com.dazzle.asklepios.web.rest.vm.teleconsultation.TeleconsultationCallLogVM;
import com.dazzle.asklepios.web.rest.vm.teleconsultation.TeleconsultationRequestVM;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class TeleconsultationRequestService {

    private static final String ENTITY = "teleconsultationRequest";
    private static final int DEFAULT_DURATION_MINUTES = 15;

    private final TeleconsultationRequestRepository requestRepository;
    private final TeleconsultationCallLogRepository callLogRepository;
    private final PatientRepository patientRepository;
    private final AppointmentRepository appointmentRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final PatientEncounterService patientEncounterService;
    private final FacilityClient facilityClient;
    private final DepartmentHelper departmentHelper;
    private final NotificationHelper notificationHelper;

    public TeleconsultationRequestVM create(TeleconsultationRequestCreateDTO dto) {
        Patient patient = patientRepository.findById(dto.patientId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Patient not found with id " + dto.patientId(),
                        ENTITY,
                        "patient.notfound"
                ));
        Long departmentId = dto.departmentId() != null
                ? dto.departmentId()
                : defaultTeleconsultationDepartmentId(dto.facilityId());
        DepartmentDTO department = requireTeleconsultationDepartment(departmentId);
        if (department.facilityId() != null && !department.facilityId().equals(dto.facilityId())) {
            throw new BadRequestAlertException(
                    "Department does not belong to the facility",
                    ENTITY,
                    "department.facilityMismatch"
            );
        }

        TeleconsultationRequest request = new TeleconsultationRequest();
        request.setPatient(patient);
        request.setFacilityId(dto.facilityId());
        request.setDepartmentId(department.id());
        request.setChiefComplaint(dto.chiefComplaint().trim());
        request.setPriority(dto.priority() == null ? TeleconsultationPriority.NORMAL : dto.priority());
        request.setStatus(TeleconsultationRequestStatus.REQUESTED);
        request.setRequestedAt(Instant.now());
        request.setRequestedBy(currentUsername());
        TeleconsultationRequest saved = requestRepository.save(request);
        notifyRequestCreated(saved, department, patient);
        return toVm(saved);
    }

    @Transactional(readOnly = true)
    public Page<TeleconsultationRequestVM> search(
            Long facilityId,
            TeleconsultationRequestStatus status,
            TeleconsultationPriority priority,
            String patientName,
            Long departmentId,
            Pageable pageable
    ) {
        Page<TeleconsultationRequest> page = requestRepository.findAll(
                searchSpec(facilityId, status, priority, patientName, departmentId),
                pageable
        );
        Map<Long, PatientEncounter> encounters = encountersById(page.getContent());
        Map<Long, String> departmentNames = departmentNames(page.getContent());
        return page.map(request -> {
            PatientEncounter encounter = request.getEncounterId() == null
                    ? null
                    : encounters.get(request.getEncounterId());
            return TeleconsultationRequestVM.of(
                    request,
                    encounter == null ? null : encounter.getStatus(),
                    encounter == null ? null : encounter.getEncounterNumber(),
                    departmentNames.get(request.getDepartmentId())
            );
        });
    }

    public TeleconsultationRequestVM accept(Long id) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.REQUESTED, "Accept is allowed only for a requested teleconsultation");
        DepartmentDTO department = requireTeleconsultationDepartment(request.getDepartmentId());
        if (department.encounterType() == null) {
            throw new BadRequestAlertException(
                    "Department encounter type is not configured",
                    ENTITY,
                    "encounterType.required"
            );
        }

        int durationMinutes = department.defaultDurationMinutes() != null && department.defaultDurationMinutes() > 0
                ? department.defaultDurationMinutes()
                : DEFAULT_DURATION_MINUTES;
        Instant start = Instant.now();
        EncounterPriority priority = request.getPriority() == TeleconsultationPriority.URGENT
                ? EncounterPriority.URGENT
                : EncounterPriority.NORMAL;

        Appointment appointment = new Appointment();
        appointment.setFacilityId(request.getFacilityId());
        appointment.setDepartmentId(department.id());
        appointment.setResourceType(TemplateType.DEPARTMENT);
        appointment.setResourceId(department.id());
        appointment.setPatient(request.getPatient());
        appointment.setStartDatetime(start);
        appointment.setEndDatetime(start.plusSeconds(durationMinutes * 60L));
        appointment.setBookingMode(BookingMode.QUICK);
        appointment.setStatus(AppointmentStatus.CHECKED_IN);
        appointment.setPriority(priority);
        appointment.setRequireConfirmation(false);
        appointment.setRequirePractitioner(false);
        appointment.setDeferred(false);
        appointment.setService(EncounterReason.VIRTUAL_VISIT);
        appointment.setCapacityIndex(1);
        appointment.setNote(request.getChiefComplaint());
        appointment.setReason(request.getChiefComplaint());
        Appointment savedAppointment = appointmentRepository.save(appointment);

        PatientEncounter encounter = patientEncounterService.create(new PatientEncounterCreateDTO(
                request.getPatient().getId(),
                request.getFacilityId(),
                department.id(),
                null,
                savedAppointment.getId(),
                department.encounterType(),
                EncounterReason.VIRTUAL_VISIT,
                null,
                priority,
                "TELECONSULTATION",
                null,
                null,
                null,
                request.getChiefComplaint(),
                LocalDate.now(),
                LocalTime.now(),
                TreatmentStatus.NEW,
                request.getChiefComplaint()
        ));

        if (!Boolean.TRUE.equals(department.requireBilling())
                && encounter.getStatus() == TreatmentStatus.PENDING_PAYMENT) {
            encounter.setStatus(TreatmentStatus.NEW);
            encounter = patientEncounterRepository.save(encounter);
        }

        request.setEncounterId(encounter.getId());
        request.setStatus(TeleconsultationRequestStatus.ACCEPTED);
        request.setAcceptedAt(Instant.now());
        request.setAcceptedBy(currentUsername());
        return toVm(requestRepository.save(request));
    }

    public TeleconsultationRequestVM reject(Long id, TeleconsultationReasonDTO dto) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.REQUESTED, "Reject is allowed only before a visit is created");
        request.setStatus(TeleconsultationRequestStatus.REJECTED);
        request.setRejectedAt(Instant.now());
        request.setRejectedBy(currentUsername());
        request.setRejectionReason(dto.reason().trim());
        return toVm(requestRepository.save(request));
    }

    public TeleconsultationRequestVM cancel(Long id, TeleconsultationReasonDTO dto) {
        TeleconsultationRequest request = require(id);
        if (request.getStatus() != TeleconsultationRequestStatus.ACCEPTED) {
            throw new BadRequestAlertException(
                    "Cancel is allowed only after the visit is created and before the call starts",
                    ENTITY,
                    "cancel.notAllowed"
            );
        }
        patientEncounterService.cancelEncounter(request.getEncounterId(), dto.reason().trim());
        request.setStatus(TeleconsultationRequestStatus.CANCELLED);
        request.setCancelledAt(Instant.now());
        request.setCancelledBy(currentUsername());
        request.setCancellationReason(dto.reason().trim());
        return toVm(requestRepository.save(request));
    }

    public TeleconsultationRequestVM startCall(Long id) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.ACCEPTED, "Start call is allowed only for an accepted request");
        PatientEncounter encounter = patientEncounterRepository.findById(request.getEncounterId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Visit not found for teleconsultation " + id,
                        ENTITY,
                        "encounter.notfound"
                ));
        if (encounter.getStatus() != TreatmentStatus.NEW) {
            throw new BadRequestAlertException(
                    "Start call is allowed only when the visit is NEW",
                    ENTITY,
                    "visit.notReady"
            );
        }

        patientEncounterService.startEncounter(encounter.getId());
        String username = currentUsername();
        Instant now = Instant.now();

        TeleconsultationCallLog callLog = new TeleconsultationCallLog();
        callLog.setRequest(request);
        callLog.setStartedBy(username);
        callLog.setStartedAt(now);
        callLogRepository.save(callLog);

        request.setStatus(TeleconsultationRequestStatus.IN_CALL);
        request.setCallStartedAt(now);
        request.setCallStartedBy(username);
        return toVm(requestRepository.save(request));
    }

    public TeleconsultationRequestVM endCall(Long id) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.IN_CALL, "End call is allowed only while the call is in progress");
        closeOpenCall(request);
        request.setCallEndedAt(Instant.now());
        request.setCallEndedBy(currentUsername());
        return toVm(requestRepository.save(request));
    }

    public TeleconsultationRequestVM complete(Long id) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.IN_CALL, "Complete is allowed only while the call is in progress");
        closeOpenCall(request);
        patientEncounterService.completeEncounter(request.getEncounterId());
        if (request.getCallEndedAt() == null) {
            request.setCallEndedAt(Instant.now());
            request.setCallEndedBy(currentUsername());
        }
        request.setStatus(TeleconsultationRequestStatus.COMPLETED);
        request.setCompletedAt(Instant.now());
        request.setCompletedBy(currentUsername());
        return toVm(requestRepository.save(request));
    }

    @Transactional(readOnly = true)
    public List<TeleconsultationCallLogVM> callLogs(Long id) {
        require(id);
        return callLogRepository.findByRequest_IdOrderByStartedAtDesc(id).stream()
                .map(TeleconsultationCallLogVM::of)
                .toList();
    }

    public TeleconsultationRequestVM saveProgressNote(Long id, TeleconsultationProgressNoteDTO dto) {
        TeleconsultationRequest request = require(id);
        requireStatus(request, TeleconsultationRequestStatus.IN_CALL, "Progress notes are saved during the call");
        request.setProgressNote(dto.note().trim());
        return toVm(requestRepository.save(request));
    }

    private void closeOpenCall(TeleconsultationRequest request) {
        callLogRepository.findFirstByRequest_IdAndClosedAtIsNullOrderByStartedAtDesc(request.getId())
                .ifPresent(callLog -> {
                    callLog.setClosedAt(Instant.now());
                    callLog.setClosedBy(currentUsername());
                    callLogRepository.save(callLog);
                });
    }

    private void notifyRequestCreated(
            TeleconsultationRequest request,
            DepartmentDTO department,
            Patient patient
    ) {
        try {
            boolean staffCaller = isStaffCaller();
            String login = staffCaller ? SecurityUtils.getCurrentUserLogin().orElse(null) : null;
            Map<String, List<NotificationResolvedRecipientDTO>> recipientsByRule =
                    notificationHelper.resolveRecipients(
                            request.getDepartmentId(),
                            login,
                            staffCaller ? request.getRequestedBy() : null,
                            patient,
                            null,
                            !staffCaller
                    );
            notificationHelper.sendNotification(
                    request.getFacilityId(),
                    NotificationCode.TELECONSULTATION_REQUEST_CREATED,
                    recipientsByRule,
                    requestNotificationData(request, department, patient),
                    "TELECONSULTATION_REQUEST",
                    request.getId()
            );
        } catch (Exception e) {
            log.warn(
                    "[NOTIFICATION] Failed to send teleconsultation request notification. requestId={}, error={}",
                    request != null ? request.getId() : null,
                    e.getMessage()
            );
        }
    }

    private boolean isStaffCaller() {
        if (SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.PATIENT)) {
            return false;
        }
        return SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.USER)
                || SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.ADMIN);
    }

    private Map<String, Object> requestNotificationData(
            TeleconsultationRequest request,
            DepartmentDTO department,
            Patient patient
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        String patientName = patient == null
                ? ""
                : ((patient.getFirstName() == null ? "" : patient.getFirstName()) + " "
                + (patient.getLastName() == null ? "" : patient.getLastName())).trim();
        data.put("patient_name", patientName);
        data.put("patient_mrn", patient == null || patient.getMedicalRecordNumber() == null
                ? ""
                : patient.getMedicalRecordNumber());
        data.put("department_name", department == null || department.name() == null ? "" : department.name());
        data.put("chief_complaint", request.getChiefComplaint() == null ? "" : request.getChiefComplaint());
        data.put("priority", request.getPriority() == TeleconsultationPriority.URGENT ? "Urgent" : "Normal");
        data.put("request_id", request.getId());
        return data;
    }

    private Long defaultTeleconsultationDepartmentId(Long facilityId) {
        FacilityDTO facility = facilityClient.getFacility(facilityId);
        if (facility == null || facility.defaultTeleConsultationDepartmentId() == null) {
            throw new BadRequestAlertException(
                    "Facility has no default teleconsultation department",
                    ENTITY,
                    "defaultDepartment.required"
            );
        }
        return facility.defaultTeleConsultationDepartmentId();
    }

    private DepartmentDTO requireTeleconsultationDepartment(Long departmentId) {
        DepartmentDTO department = departmentHelper.getDepartment(departmentId);
        if (department == null
                || !Boolean.TRUE.equals(department.isActive())
                || !Boolean.TRUE.equals(department.teleconsultationEnabled())) {
            throw new BadRequestAlertException(
                    "Teleconsultation department must be active and enabled",
                    ENTITY,
                    "department.notTeleconsultation"
            );
        }
        return department;
    }

    private TeleconsultationRequest require(Long id) {
        return requestRepository.findById(id)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Teleconsultation request not found with id " + id,
                        ENTITY,
                        "id.notfound"
                ));
    }

    private void requireStatus(TeleconsultationRequest request, TeleconsultationRequestStatus expected, String message) {
        if (request.getStatus() != expected) {
            throw new BadRequestAlertException(message, ENTITY, "status.notAllowed");
        }
    }

    private TeleconsultationRequestVM toVm(TeleconsultationRequest request) {
        PatientEncounter encounter = request.getEncounterId() == null
                ? null
                : patientEncounterRepository.findById(request.getEncounterId()).orElse(null);
        return TeleconsultationRequestVM.of(
                request,
                encounter == null ? null : encounter.getStatus(),
                encounter == null ? null : encounter.getEncounterNumber(),
                departmentName(request.getDepartmentId())
        );
    }

    private Map<Long, String> departmentNames(List<TeleconsultationRequest> requests) {
        Map<Long, String> names = new LinkedHashMap<>();
        requests.stream()
                .map(TeleconsultationRequest::getDepartmentId)
                .filter(id -> id != null)
                .distinct()
                .forEach(id -> names.put(id, departmentName(id)));
        return names;
    }

    private String departmentName(Long departmentId) {
        if (departmentId == null) {
            return null;
        }
        try {
            DepartmentDTO department = departmentHelper.getDepartment(departmentId);
            return department == null ? null : department.name();
        } catch (Exception e) {
            log.warn(
                    "[TELECONSULTATION] Department name lookup failed. departmentId={}, error={}",
                    departmentId,
                    e.getMessage()
            );
            return null;
        }
    }

    private Map<Long, PatientEncounter> encountersById(List<TeleconsultationRequest> requests) {
        List<Long> encounterIds = requests.stream()
                .map(TeleconsultationRequest::getEncounterId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        if (encounterIds.isEmpty()) {
            return Map.of();
        }
        return patientEncounterRepository.findAllById(encounterIds).stream()
                .collect(Collectors.toMap(PatientEncounter::getId, encounter -> encounter));
    }

    private Specification<TeleconsultationRequest> searchSpec(
            Long facilityId,
            TeleconsultationRequestStatus status,
            TeleconsultationPriority priority,
            String patientName,
            Long departmentId
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("facilityId"), facilityId));
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (priority != null) {
                predicates.add(cb.equal(root.get("priority"), priority));
            }
            if (departmentId != null) {
                predicates.add(cb.equal(root.get("departmentId"), departmentId));
            }
            if (patientName != null && !patientName.isBlank()) {
                String like = "%" + patientName.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("patient").get("firstName")), like),
                        cb.like(cb.lower(root.get("patient").get("lastName")), like)
                ));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private String currentUsername() {
        return SecurityUtils.getCurrentUserLogin().orElse("system");
    }
}
