package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimTrackingCriteria;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimTrackingSyncResponse;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.ClaimTrackingSpecification;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Refreshes the registry's open claims from Waseel before a search, using Waseel's claim search by payer and period.
 * No call is made when nothing matching the search is still waiting for a result.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClaimTrackingSyncService {

    /** Waseel rejects a claim search longer than 10 days (both ends included). */
    static final int MAX_SEARCH_DAYS = 10;

    /** A day of margin before each claim date so times near midnight are not missed. */
    static final int MARGIN_DAYS = 1;

    private final ClaimRequestRepository claimRequestRepository;
    private final WaseelClaimService waseelClaimService;
    private final ClaimStatusRefreshService claimStatusRefreshService;
    private final PatientEncounterRepository patientEncounterRepository;

    /**
     * Waseel's claim search period is the claim date we send, which is the encounter date, not the day the
     * claim was uploaded. Falls back to the upload day when the encounter has no date.
     */
    static LocalDate claimDate(ClaimRequest claim, LocalDate encounterDate) {
        return encounterDate != null
                ? encounterDate
                : claim.getSubmittedAt().atZone(ZoneOffset.UTC).toLocalDate();
    }

    public ClaimTrackingSyncResponse sync(ClaimTrackingCriteria criteria) {
        String payerNphiesId = criteria.payerNphiesId() == null ? null : criteria.payerNphiesId().trim();
        if (payerNphiesId == null || payerNphiesId.isEmpty()) {
            return new ClaimTrackingSyncResponse(0, 0);
        }

        List<ClaimRequest> openClaims = claimRequestRepository.findAll(
                        ClaimTrackingSpecification.of(criteria).and(ClaimTrackingSpecification.awaitingWaseelResult())
                ).stream()
                .filter(claim -> claim.getSubmittedAt() != null)
                .toList();
        if (openClaims.isEmpty()) {
            return new ClaimTrackingSyncResponse(0, 0);
        }

        Map<Long, String> provClaimNoById = openClaims.stream()
                .collect(Collectors.toMap(ClaimRequest::getId, ClaimRequest::getProvClaimNo));

        int updated = 0;
        int failedWindows = 0;
        List<SearchWindow> windows = searchWindows(claimDates(openClaims));
        for (SearchWindow window : windows) {
            try {
                JsonNode results = waseelClaimService.searchClaims(payerNphiesId, window.from(), window.to());
                updated += claimStatusRefreshService.applySearchResults(provClaimNoById, results);
            } catch (RestClientException ex) {
                failedWindows++;
                log.warn("[CLAIM_SYNC] Claim search failed payerNphiesId={} from={} to={}",
                        payerNphiesId, window.from(), window.to(), ex);
            }
        }
        if (failedWindows == windows.size()) {
            throw new IllegalStateException("Waseel claim search failed for every period");
        }

        log.info("[CLAIM_SYNC] payerNphiesId={} checked={} windows={} failedWindows={} updated={}",
                payerNphiesId, openClaims.size(), windows.size(), failedWindows, updated);
        return new ClaimTrackingSyncResponse(openClaims.size(), updated);
    }

    /** The claim date of each claim, read from all their encounters in one query, oldest first. */
    private List<LocalDate> claimDates(List<ClaimRequest> claims) {
        Map<Long, LocalDate> encounterDates = new HashMap<>();
        patientEncounterRepository.findAllById(
                        claims.stream().map(ClaimRequest::getEncounterId).filter(Objects::nonNull).distinct().toList()
                )
                .stream()
                .filter(encounter -> encounter.getEncounterDate() != null)
                .forEach(encounter -> encounterDates.put(encounter.getId(), encounter.getEncounterDate()));

        return claims.stream()
                .map(claim -> claimDate(claim, encounterDates.get(claim.getEncounterId())))
                .sorted()
                .toList();
    }

    /**
     * Covers the claim dates with as few searches of at most {@link #MAX_SEARCH_DAYS} days as possible.
     * Days without open claims are never searched.
     */
    private List<SearchWindow> searchWindows(List<LocalDate> claimDates) {
        List<SearchWindow> windows = new ArrayList<>();
        SearchWindow current = null;
        for (LocalDate claimDate : claimDates) {
            if (current != null && !claimDate.plusDays(MARGIN_DAYS).isAfter(current.to())) {
                continue;
            }
            LocalDate from = claimDate.minusDays(MARGIN_DAYS);
            current = new SearchWindow(from, from.plusDays(MAX_SEARCH_DAYS - 1L));
            windows.add(current);
        }
        return windows;
    }

    private record SearchWindow(LocalDate from, LocalDate to) {
    }
}
