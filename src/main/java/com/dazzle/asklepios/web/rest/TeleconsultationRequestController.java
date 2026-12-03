package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.domain.enumeration.TeleconsultationPriority;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
import com.dazzle.asklepios.security.AuthoritiesConstants;
import com.dazzle.asklepios.service.TeleconsultationRequestService;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationProgressNoteDTO;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationReasonDTO;
import com.dazzle.asklepios.service.dto.teleconsultation.TeleconsultationRequestCreateDTO;
import com.dazzle.asklepios.web.rest.Helper.PaginationUtil;
import com.dazzle.asklepios.web.rest.vm.teleconsultation.TeleconsultationCallLogVM;
import com.dazzle.asklepios.web.rest.vm.teleconsultation.TeleconsultationRequestVM;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/patient")
@RequiredArgsConstructor
public class TeleconsultationRequestController {

    private final TeleconsultationRequestService teleconsultationRequestService;

    @PostMapping("/teleconsultation-requests")
    public ResponseEntity<TeleconsultationRequestVM> create(@Valid @RequestBody TeleconsultationRequestCreateDTO dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(teleconsultationRequestService.create(dto));
    }

    @GetMapping("/teleconsultation-requests")
    public ResponseEntity<List<TeleconsultationRequestVM>> search(
            @RequestParam Long facilityId,
            @RequestParam(required = false) TeleconsultationRequestStatus status,
            @RequestParam(required = false) TeleconsultationPriority priority,
            @RequestParam(required = false) String patientName,
            @RequestParam(required = false) Long departmentId,
            Pageable pageable
    ) {
        Page<TeleconsultationRequestVM> page = teleconsultationRequestService.search(
                facilityId,
                status,
                priority,
                patientName,
                departmentId,
                pageable
        );
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(
                ServletUriComponentsBuilder.fromCurrentRequest(),
                page
        );
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    /**
     * Mobile patient list: returns teleconsultation requests for the authenticated patient.
     * Optional filters: facilityId, status. Sort example: requestedAt,desc.
     */
    @PreAuthorize("hasAuthority('" + AuthoritiesConstants.PATIENT + "')")
    @GetMapping("/teleconsultation-requests/mobile")
    public ResponseEntity<List<TeleconsultationRequestVM>> searchForAuthenticatedPatient(
            @RequestParam(required = false) Long facilityId,
            @RequestParam(required = false) TeleconsultationRequestStatus status,
            Pageable pageable
    ) {
        Page<TeleconsultationRequestVM> page = teleconsultationRequestService.searchForAuthenticatedPatient(
                facilityId,
                status,
                pageable
        );
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(
                ServletUriComponentsBuilder.fromCurrentRequest(),
                page
        );
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    /**
     * Mobile patient cancel: the authenticated patient can cancel their own request
     * while status is REQUESTED or ACCEPTED.
     */
    @PreAuthorize("hasAuthority('" + AuthoritiesConstants.PATIENT + "')")
    @PostMapping("/teleconsultation-requests/mobile/{id}/cancel")
    public ResponseEntity<TeleconsultationRequestVM> cancelForAuthenticatedPatient(
            @PathVariable Long id,
            @Valid @RequestBody TeleconsultationReasonDTO dto
    ) {
        return ResponseEntity.ok(teleconsultationRequestService.cancelForAuthenticatedPatient(id, dto));
    }

    @GetMapping("/teleconsultation-requests/{id}/call-logs")
    public ResponseEntity<List<TeleconsultationCallLogVM>> callLogs(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.callLogs(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/accept")
    public ResponseEntity<TeleconsultationRequestVM> accept(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.accept(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/reject")
    public ResponseEntity<TeleconsultationRequestVM> reject(
            @PathVariable Long id,
            @Valid @RequestBody TeleconsultationReasonDTO dto
    ) {
        return ResponseEntity.ok(teleconsultationRequestService.reject(id, dto));
    }

    @PostMapping("/teleconsultation-requests/{id}/cancel")
    public ResponseEntity<TeleconsultationRequestVM> cancel(
            @PathVariable Long id,
            @Valid @RequestBody TeleconsultationReasonDTO dto
    ) {
        return ResponseEntity.ok(teleconsultationRequestService.cancel(id, dto));
    }

    @PostMapping("/teleconsultation-requests/{id}/start-call")
    public ResponseEntity<TeleconsultationRequestVM> startCall(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.startCall(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/patient-joined")
    public ResponseEntity<TeleconsultationRequestVM> patientJoined(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.markPatientJoined(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/patient-left")
    public ResponseEntity<TeleconsultationRequestVM> patientLeft(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.markPatientLeft(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/end-call")
    public ResponseEntity<TeleconsultationRequestVM> endCall(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.endCall(id));
    }

    @PostMapping("/teleconsultation-requests/{id}/complete")
    public ResponseEntity<TeleconsultationRequestVM> complete(@PathVariable Long id) {
        return ResponseEntity.ok(teleconsultationRequestService.complete(id));
    }

    @PutMapping("/teleconsultation-requests/{id}/progress-note")
    public ResponseEntity<TeleconsultationRequestVM> saveProgressNote(
            @PathVariable Long id,
            @Valid @RequestBody TeleconsultationProgressNoteDTO dto
    ) {
        return ResponseEntity.ok(teleconsultationRequestService.saveProgressNote(id, dto));
    }
}
