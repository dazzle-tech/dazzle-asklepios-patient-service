package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.ClaimWaseelResponseLog;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimWaseelResponseSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimWaseelResponseLogResponse;
import com.dazzle.asklepios.repository.ClaimWaseelResponseLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Keeps the Waseel response behind every change of a claim's decision, so each status and approved
 * amount we acted on can be traced back to what Waseel actually returned.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class ClaimWaseelResponseLogService {

    private final ClaimWaseelResponseLogRepository claimWaseelResponseLogRepository;

    /** Builds the entry from the claim as it stands after the response was applied. Not saved yet. */
    public ClaimWaseelResponseLog entry(
            ClaimRequest claim,
            ClaimWaseelResponseSource source,
            String responseJson
    ) {
        return ClaimWaseelResponseLog.builder()
                .claimRequestId(claim.getId())
                .source(source)
                .waseelStatus(claim.getWaseelStatus())
                .claimStatus(claim.getStatus())
                .approvedAmount(claim.getApprovedAmount())
                .responseJson(responseJson)
                .build();
    }

    public void record(ClaimRequest claim, ClaimWaseelResponseSource source, String responseJson) {
        claimWaseelResponseLogRepository.save(entry(claim, source, responseJson));
    }

    public void saveAll(List<ClaimWaseelResponseLog> entries) {
        if (!entries.isEmpty()) {
            claimWaseelResponseLogRepository.saveAll(entries);
        }
    }

    /**
     * The Waseel response the claim's decision came from: the one its settlement was based on once settled,
     * otherwise the latest.
     */
    @Transactional(readOnly = true)
    public Optional<ClaimWaseelResponseLog> decisionResponse(ClaimRequest claim) {
        return claim.getSettlementResponseLogId() != null
                ? claimWaseelResponseLogRepository.findById(claim.getSettlementResponseLogId())
                : claimWaseelResponseLogRepository.findFirstByClaimRequestIdOrderByIdDesc(claim.getId());
    }

    @Transactional(readOnly = true)
    public Optional<Long> latestId(Long claimId) {
        return claimWaseelResponseLogRepository.findFirstByClaimRequestIdOrderByIdDesc(claimId)
                .map(ClaimWaseelResponseLog::getId);
    }

    @Transactional(readOnly = true)
    public List<ClaimWaseelResponseLogResponse> findByClaim(Long claimId) {
        return claimWaseelResponseLogRepository.findByClaimRequestIdOrderByIdDesc(claimId)
                .stream()
                .map(entry -> new ClaimWaseelResponseLogResponse(
                        entry.getId(),
                        entry.getSource(),
                        entry.getWaseelStatus(),
                        WaseelClaimStatus.labelOf(entry.getWaseelStatus()),
                        entry.getClaimStatus(),
                        entry.getApprovedAmount(),
                        entry.getResponseJson(),
                        entry.getCreatedDate(),
                        entry.getCreatedBy()
                ))
                .toList();
    }
}
