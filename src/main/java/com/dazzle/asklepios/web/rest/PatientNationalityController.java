package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.service.PatientNationalityService;
import com.dazzle.asklepios.service.dto.PatientNationalityResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patient")
@RequiredArgsConstructor
public class PatientNationalityController {

    private final PatientNationalityService patientNationalityService;

    /** The patient's nationality: from the profile, otherwise from the identity document's issuing country. */
    @GetMapping("/patients/{patientId}/nationality")
    public PatientNationalityResponse getNationality(@PathVariable Long patientId) {
        return patientNationalityService.nationality(patientId);
    }
}
