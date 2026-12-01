package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.service.FollowUpEpisodeService;
import com.dazzle.asklepios.domain.enumeration.billing.BillingCoverageType;
import jakarta.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patient")
public class FollowUpEpisodeController {

    private static final Logger LOG = LoggerFactory.getLogger(FollowUpEpisodeController.class);

    private final FollowUpEpisodeService followUpEpisodeService;

    public FollowUpEpisodeController(FollowUpEpisodeService followUpEpisodeService) {
        this.followUpEpisodeService = followUpEpisodeService;
    }

    /**
     * Follow up details of a visit for the Payment screen, checked against the coverage chosen there
     * (coverageType / patientInsuranceId; else the coverage saved on the visit). 204 when the visit is not
     * a follow up of a Follow Up Setup episode.
     */
    @GetMapping("/encounter/{id}/follow-up")
    public ResponseEntity<FollowUpEpisodeService.FollowUpVisitInfo> followUpInfo(
            @PathVariable("id") @NotNull Long id,
            @RequestParam(required = false) BillingCoverageType coverageType,
            @RequestParam(required = false) Long patientInsuranceId
    ) {
        LOG.debug("REST follow up info encounterId={} coverageType={} patientInsuranceId={}",
                id, coverageType, patientInsuranceId);
        return followUpEpisodeService.visitInfo(id, coverageType, patientInsuranceId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
