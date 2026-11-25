package com.dazzle.asklepios.integration.zatca.service;

import com.dazzle.asklepios.client.setup.FacilityClient;
import com.dazzle.asklepios.client.setup.dto.FacilityDTO;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Whether a claim's visit took place in a facility licensed for ZATCA e-invoicing (Facility setup ->
 * Configuration). Only those claims are invoiced to ZATCA. A facility whose setup cannot be read counts as
 * not licensed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ZatcaFacilityLicense {

    private final PatientEncounterRepository patientEncounterRepository;
    private final FacilityClient facilityClient;

    public boolean isLicensed(ClaimRequest claim) {
        return licensedClaimIds(List.of(claim)).contains(claim.getId());
    }

    /** The claims, of a page for instance, in a licensed facility: one encounter query, one setup read per facility. */
    public Set<Long> licensedClaimIds(List<ClaimRequest> claims) {
        List<Long> encounterIds = claims.stream()
                .map(ClaimRequest::getEncounterId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (encounterIds.isEmpty()) {
            return Set.of();
        }
        Map<Long, Long> facilityByEncounter = patientEncounterRepository.findAllById(encounterIds).stream()
                .filter(encounter -> encounter.getFacilityId() != null)
                .collect(Collectors.toMap(PatientEncounter::getId, PatientEncounter::getFacilityId));
        Map<Long, Boolean> licensedByFacility = new HashMap<>();
        return claims.stream()
                .filter(claim -> {
                    Long facilityId = facilityByEncounter.get(claim.getEncounterId());
                    return facilityId != null && licensedByFacility.computeIfAbsent(facilityId, this::facilityLicensed);
                })
                .map(ClaimRequest::getId)
                .collect(Collectors.toSet());
    }

    private boolean facilityLicensed(Long facilityId) {
        try {
            FacilityDTO facility = facilityClient.getFacility(facilityId);
            return facility != null && Boolean.TRUE.equals(facility.zatcaLicensed());
        } catch (RuntimeException ex) {
            log.warn("[ZATCA] Facility setup not read facilityId={}", facilityId, ex);
            return false;
        }
    }
}
