package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.client.setup.dto.DepartmentDTO;
import com.dazzle.asklepios.client.setup.dto.PractitionerDTO;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimEncounterCareResponse;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.service.helper.DepartmentHelper;
import com.dazzle.asklepios.service.helper.PractitionerHelper;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The clinic and doctor of a claim's visit, read from the setup service. A name that cannot be read is left
 * empty so the claim preview still opens.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ClaimEncounterCareService {

    private final ClaimRequestRepository claimRequestRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final DepartmentHelper departmentHelper;
    private final PractitionerHelper practitionerHelper;

    public ClaimEncounterCareResponse find(Long claimId) {
        ClaimRequest claim = claimRequestRepository.findById(claimId)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Claim not found with id " + claimId,
                        "claim",
                        "claim.notfound"
                ));
        PatientEncounter encounter = claim.getEncounterId() == null
                ? null
                : patientEncounterRepository.findById(claim.getEncounterId()).orElse(null);
        if (encounter == null) {
            return new ClaimEncounterCareResponse(null, null);
        }
        return new ClaimEncounterCareResponse(
                clinicName(encounter.getDepartmentId()),
                doctorName(encounter.getPractitionerId())
        );
    }

    private String clinicName(Long departmentId) {
        if (departmentId == null) {
            return null;
        }
        try {
            DepartmentDTO department = departmentHelper.getDepartment(departmentId);
            return department == null ? null : department.name();
        } catch (RuntimeException ex) {
            log.warn("[CLAIM_PREVIEW] Clinic name not read departmentId={}", departmentId, ex);
            return null;
        }
    }

    private String doctorName(Long practitionerId) {
        if (practitionerId == null) {
            return null;
        }
        try {
            PractitionerDTO practitioner = practitionerHelper.getPractitioner(practitionerId);
            if (practitioner == null) {
                return null;
            }
            String name = Stream.of(practitioner.firstName(), practitioner.lastName())
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(part -> !part.isEmpty())
                    .collect(Collectors.joining(" "));
            return name.isEmpty() ? null : name;
        } catch (RuntimeException ex) {
            log.warn("[CLAIM_PREVIEW] Doctor name not read practitionerId={}", practitionerId, ex);
            return null;
        }
    }
}
