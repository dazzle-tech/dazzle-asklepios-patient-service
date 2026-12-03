package com.dazzle.asklepios.service;

import com.dazzle.asklepios.domain.Appointment;
import com.dazzle.asklepios.domain.TeleconsultationRequest;
import com.dazzle.asklepios.domain.enumeration.AppointmentStatus;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
import com.dazzle.asklepios.repository.AppointmentRepository;
import com.dazzle.asklepios.repository.TeleconsultationRequestRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class TeleconsultationRequestAutoNoShowScheduler {

    @Value("${patient.teleconsultation.auto-no-show.job-zone:Asia/Hebron}")
    private String jobZone;

    @Value("${patient.teleconsultation.auto-no-show.system-job-user:SYSTEM_JOB}")
    private String systemJobUser;

    @Value("${patient.teleconsultation.auto-no-show.no-show-reason:Not Specified}")
    private String noShowReason;

    private final TeleconsultationRequestRepository requestRepository;
    private final AppointmentRepository appointmentRepository;

    /**
     * Marks still-REQUESTED teleconsultation requests from the previous day as NO_SHOW.
     * Runs daily at 07:00 in the configured job zone.
     */
    @Scheduled(
            cron = "${patient.teleconsultation.auto-no-show.cron:0 0 7 * * *}",
            zone = "${patient.teleconsultation.auto-no-show.job-zone:Asia/Hebron}"
    )
    @Transactional
    public void markPreviousDayRequestedAsNoShow() {
        ZoneId zone = ZoneId.of(jobZone);
        LocalDate today = LocalDate.now(zone);
        LocalDate previousDay = today.minusDays(1);
        Instant fromInclusive = previousDay.atStartOfDay(zone).toInstant();
        Instant toExclusive = today.atStartOfDay(zone).toInstant();

        List<TeleconsultationRequest> requests =
                requestRepository.findByStatusAndRequestedAtGreaterThanEqualAndRequestedAtLessThan(
                        TeleconsultationRequestStatus.REQUESTED,
                        fromInclusive,
                        toExclusive
                );

        if (requests.isEmpty()) {
            log.info(
                    "[TELECONSULTATION_NO_SHOW] No REQUESTED requests found for previous day {}",
                    previousDay
            );
            return;
        }

        Instant now = Instant.now();
        List<TeleconsultationRequest> updatedRequests = new ArrayList<>(requests.size());
        List<Appointment> updatedAppointments = new ArrayList<>();

        for (TeleconsultationRequest request : requests) {
            request.setStatus(TeleconsultationRequestStatus.NO_SHOW);
            request.setLastModifiedBy(systemJobUser);
            request.setLastModifiedDate(now);
            updatedRequests.add(request);

            if (request.getAppointmentId() == null) {
                continue;
            }
            appointmentRepository.findById(request.getAppointmentId()).ifPresent(appointment -> {
                if (appointment.getStatus() == AppointmentStatus.CANCELLED
                        || appointment.getStatus() == AppointmentStatus.NO_SHOW
                        || appointment.getStatus() == AppointmentStatus.CHECKED_IN
                        || appointment.getStatus() == AppointmentStatus.IN_SERVICE
                        || appointment.getStatus() == AppointmentStatus.COMPLETED) {
                    return;
                }
                appointment.setStatus(AppointmentStatus.NO_SHOW);
                appointment.setNoShowReason(noShowReason);
                appointment.setLastModifiedBy(systemJobUser);
                appointment.setLastModifiedDate(now);
                updatedAppointments.add(appointment);
            });
        }

        requestRepository.saveAll(updatedRequests);
        if (!updatedAppointments.isEmpty()) {
            appointmentRepository.saveAll(updatedAppointments);
        }

        log.info(
                "[TELECONSULTATION_NO_SHOW] Marked {} REQUESTED requests as NO_SHOW for previous day {} (appointments updated={})",
                updatedRequests.size(),
                previousDay,
                updatedAppointments.size()
        );
    }
}
