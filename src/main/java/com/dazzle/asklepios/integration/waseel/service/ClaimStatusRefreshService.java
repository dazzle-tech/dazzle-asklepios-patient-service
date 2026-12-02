package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.ClaimWaseelResponseLog;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimWaseelResponseSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimValidationError;
import com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimUploadResponse;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientInsuranceRepository;
import com.dazzle.asklepios.service.ClaimSettlementNumberService;
import com.dazzle.asklepios.service.PatientActivityService;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ClaimStatusRefreshService {

    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimSettlementNumberService claimSettlementNumberService;
    private final WaseelClaimService waseelClaimService;
    private final ClaimPayloadValidationService claimPayloadValidationService;
    private final ObjectMapper objectMapper;
    private final PatientActivityService patientActivityService;
    private final ClaimWaseelResponseLogService claimWaseelResponseLogService;
    private final PatientInsuranceRepository patientInsuranceRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final ClaimItemRepository claimItemRepository;
    private final Map<Long, TimedLookup> recentLookups = new ConcurrentHashMap<>();

    /** Keys of the stored response JSON that hold Waseel's claim search results. */
    private static final String CLAIM_SEARCH_KEY = "claimSearch";
    private static final String REGISTRY_SEARCH_KEY = "claimTrackingSearch";

    /** Length of claim_item.decision_reason. */
    private static final int DECISION_REASON_LIMIT = 1000;

    @Transactional
    public ClaimRequest refresh(Long claimId) {
        return refresh(claimId, true);
    }

    @Transactional
    public ClaimRequest refresh(Long claimId, boolean assignSettlement) {
        ClaimRequest claim = claimRequestRepository.findById(claimId)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Claim not found with id " + claimId,
                        "claim",
                        "notfound"
                ));

        List<ClaimValidationError> errors = new ArrayList<>();
        ClaimStatus statusBeforeSummary = claim.getStatus();
        WaseelClaimStatus waseelStatusBefore = claim.getWaseelStatus();
        BigDecimal approvedBefore = claim.getApprovedAmount();

        if (claim.getUploadId() != null) {
            try {
                WaseelClaimUploadResponse summary =
                        waseelClaimService.getUploadSummary(claim.getUploadId());
                applyUploadSummary(claim, summary);

                applySummaryStatus(claim, summary);
            } catch (RestClientException ex) {
                log.warn("[CLAIM_REFRESH] Upload summary failed claimId={} uploadId={}",
                        claimId, claim.getUploadId(), ex);
            }
        }

        JsonNode payerDecision = searchPayerDecision(claim);
        if (payerDecision != null) {
            claim.setResponseJson(mergeResponseJson(claim.getResponseJson(), REGISTRY_SEARCH_KEY, payerDecision.toString()));
        }

        errors.addAll(readStoredValidationErrors(claim.getValidationErrorsJson()));

        Map<String, List<ClaimValidationError>> notAcceptedClaims = null;
        if ("PARTIAL".equals(claim.getOutcome()) && claim.getUploadId() != null) {
            notAcceptedClaims = loadNotAcceptedClaims(claim.getUploadId(), claimId);
        }

        if (errors.isEmpty()
                && !"PARTIAL".equals(claim.getOutcome())
                && claim.getRequestJson() != null
                && !claim.getRequestJson().isBlank()) {
            errors.addAll(revalidateRequestJson(claim.getRequestJson()));
        }

        List<ClaimValidationError> uploadErrors = uploadErrorsFor(notAcceptedClaims, claim.getProvClaimNo());
        if (!uploadErrors.isEmpty()) {
            errors.addAll(uploadErrors);
        }

        claim.setValidationErrorsJson(toJson(dedupeErrors(errors)));
        applyIndividualStatus(claim, payerDecision, errors, statusBeforeSummary, notAcceptedClaims);
        if (payerDecision != null) {
            applyPayerDecision(claim, payerDecision);
            applyItemDecisions(Map.of(claim.getId(), payerDecision));
        }
        claimSettlementNumberService.applyAfterRefresh(claim, assignSettlement);

        ClaimRequest saved = claimRequestRepository.save(claim);
        if (saved.getStatus() != statusBeforeSummary
                || saved.getWaseelStatus() != waseelStatusBefore
                || !sameAmount(approvedBefore, saved.getApprovedAmount())) {
            claimWaseelResponseLogService.record(saved, ClaimWaseelResponseSource.CLAIM_REFRESH, saved.getResponseJson());
        }
        patientActivityService.recordClaimStatus(saved);
        return saved;
    }

    /**
     * Applies one claim search from Waseel to the given claims (id to provClaimNo). Claims are matched by provClaimNo;
     * only the claims Waseel returned are loaded, and a claim it did not return is left unchanged. Each returned claim keeps
     * Waseel's result as received under {@code claimTrackingSearch} in its response JSON, and every result that
     * changed a claim is also appended to the claim's Waseel response log.
     *
     * @return number of claims whose status or approved amount changed
     */
    @Transactional
    public int applySearchResults(Map<Long, String> provClaimNoById, JsonNode searchResults) {
        Map<String, JsonNode> resultsByProvClaimNo = indexByProvClaimNo(searchResults);
        List<Long> returnedIds = provClaimNoById.entrySet().stream()
                .filter(entry -> resultsByProvClaimNo.containsKey(provClaimNoKey(entry.getValue())))
                .map(Map.Entry::getKey)
                .toList();
        if (returnedIds.isEmpty()) {
            return 0;
        }

        List<ClaimRequest> returned = new ArrayList<>();
        List<ClaimRequest> changed = new ArrayList<>();
        List<ClaimWaseelResponseLog> responseLogs = new ArrayList<>();
        Map<Long, JsonNode> changedResults = new HashMap<>();
        for (ClaimRequest claim : claimRequestRepository.findAllById(returnedIds)) {
            JsonNode result = resultsByProvClaimNo.get(provClaimNoKey(claim.getProvClaimNo()));
            if (result == null) {
                continue;
            }
            claim.setResponseJson(mergeResponseJson(claim.getResponseJson(), REGISTRY_SEARCH_KEY, result.toString()));
            returned.add(claim);
            if (applySearchResult(claim, result)) {
                changed.add(claim);
                changedResults.put(claim.getId(), result);
                responseLogs.add(claimWaseelResponseLogService.entry(
                        claim,
                        ClaimWaseelResponseSource.REGISTRY_SEARCH,
                        result.toString()
                ));
            }
        }

        claimRequestRepository.saveAll(returned);
        claimWaseelResponseLogService.saveAll(responseLogs);
        applyItemDecisions(changedResults);
        changed.forEach(patientActivityService::recordClaimStatus);
        return changed.size();
    }

    /**
     * One claim from Waseel's claim search. {@code status} is the payer's decision (pended while waiting),
     * {@code totalBenefit} is the amount the payer approved and stays null until the payer decides.
     */
    private boolean applySearchResult(ClaimRequest claim, JsonNode result) {
        ClaimStatus statusBefore = claim.getStatus();
        BigDecimal amountBefore = claim.getApprovedAmount();
        WaseelClaimStatus waseelStatusBefore = claim.getWaseelStatus();

        applyPayerDecision(claim, result);

        boolean statusChanged = statusBefore != claim.getStatus();
        if (statusChanged) {
            claimSettlementNumberService.applyAfterRefresh(claim, true);
        }
        return statusChanged
                || !sameAmount(amountBefore, claim.getApprovedAmount())
                || waseelStatusBefore != claim.getWaseelStatus();
    }

    /** Reads the payer decision and approved amount of one claim search result into the claim. */
    private void applyPayerDecision(ClaimRequest claim, JsonNode result) {
        String reportedStatus = text(result.get("status"));
        WaseelClaimStatus waseelStatus = WaseelClaimStatus.fromWaseel(reportedStatus);
        if (waseelStatus == WaseelClaimStatus.UNKNOWN) {
            log.info("[CLAIM_SYNC] Unmapped Waseel claim status={} claimId={}", reportedStatus, claim.getId());
        }
        if (waseelStatus != null) {
            claim.setWaseelStatus(waseelStatus);
        }
        ClaimStatus decision = waseelStatus == null ? null : waseelStatus.claimStatus();
        if (decision == ClaimStatus.ACCEPTED) {
            claim.setStatus(ClaimStatus.ACCEPTED);
            claim.setOutcome("ACCEPTED");
        } else if (decision == ClaimStatus.REJECTED) {
            claim.setStatus(ClaimStatus.REJECTED);
            claim.setOutcome("NOT_ACCEPTED");
            claim.setMessage(firstNonBlank(text(result.get("disposition")), "The payer rejected this claim."));
        } else if (waseelStatus == WaseelClaimStatus.INVALID) {
            claim.setMessage(firstNonBlank(text(result.get("disposition")), "Waseel found this claim invalid."));
        }

        BigDecimal approved = decimal(result.get("totalBenefit"));
        if (approved != null) {
            claim.setApprovedAmount(approved.setScale(2, RoundingMode.HALF_UP));
        }
    }

    /**
     * Reads the payer decision of each claim item from the claim search results (itemList, matched by
     * sequenceNo). The items of all the given claims are loaded in one query.
     */
    private void applyItemDecisions(Map<Long, JsonNode> resultsByClaimId) {
        if (resultsByClaimId.isEmpty()) {
            return;
        }
        List<ClaimItem> items = claimItemRepository.findByClaimRequestIdIn(resultsByClaimId.keySet());
        for (ClaimItem item : items) {
            JsonNode itemResult = itemResult(resultsByClaimId.get(item.getClaimRequestId()), item.getSequence());
            if (itemResult != null) {
                applyItemDecision(item, itemResult);
            }
        }
        claimItemRepository.saveAll(items);
    }

    private JsonNode itemResult(JsonNode claimResult, Integer sequence) {
        JsonNode itemList = claimResult == null ? null : claimResult.get("itemList");
        if (sequence == null || itemList == null || !itemList.isArray()) {
            return null;
        }
        for (JsonNode itemResult : itemList) {
            if (itemResult.path("sequenceNo").asInt(-1) == sequence) {
                return itemResult;
            }
        }
        return null;
    }

    /**
     * {@code adjudications} stays null until the payer decides the item. The item's own
     * {@code benefitAmount} / {@code benefitTax} are read when the adjudication does not carry them.
     */
    private void applyItemDecision(ClaimItem item, JsonNode result) {
        JsonNode adjudications = result.get("adjudications");
        boolean decided = adjudications != null && !adjudications.isNull();
        BigDecimal approved = firstNonNull(
                decided ? decimal(adjudications.get("benefit")) : null,
                decimal(result.get("benefitAmount"))
        );
        BigDecimal approvedTax = firstNonNull(
                decided ? decimal(adjudications.get("tax")) : null,
                decimal(result.get("benefitTax"))
        );

        item.setWaseelStatus(WaseelClaimStatus.fromWaseel(text(result.get("status"))));
        item.setApprovedAmount(approved == null ? null : approved.setScale(2, RoundingMode.HALF_UP));
        item.setApprovedTax(approvedTax == null ? null : approvedTax.setScale(2, RoundingMode.HALF_UP));
        item.setDecisionReason(decided ? decisionReason(adjudications.get("adjudicationReasonCode")) : null);
    }

    /** The payer's reasons as "code - description", one per line. */
    private String decisionReason(JsonNode reasons) {
        if (reasons == null || !reasons.isArray() || reasons.isEmpty()) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        for (JsonNode reason : reasons) {
            String line = String.join(" - ", Stream.of(text(reason.get("code")), text(reason.get("description")))
                    .filter(Objects::nonNull)
                    .toList());
            if (!line.isEmpty()) {
                lines.add(line);
            }
        }
        String joined = String.join("\n", lines);
        return joined.isEmpty() ? null : joined.substring(0, Math.min(joined.length(), DECISION_REASON_LIMIT));
    }

    /**
     * The payer decision for one claim, from the same claim search the registry uses: one search of the
     * claim's period (its encounter date) for the payer of its insurance. Null when Waseel did not return the claim.
     */
    private JsonNode searchPayerDecision(ClaimRequest claim) {
        String key = provClaimNoKey(claim.getProvClaimNo());
        if (key == null || claim.getSubmittedAt() == null) {
            return null;
        }
        PatientEncounter encounter = patientEncounterRepository.findById(claim.getEncounterId()).orElse(null);
        String payerNphiesId = payerNphiesId(claim, encounter);
        if (payerNphiesId == null) {
            log.info("[CLAIM_REFRESH] Claim search skipped claimId={} provClaimNo={} (no payer NPHIES id)",
                    claim.getId(), claim.getProvClaimNo());
            return null;
        }

        LocalDate from = ClaimTrackingSyncService
                .claimDate(claim, encounter == null ? null : encounter.getEncounterDate())
                .minusDays(ClaimTrackingSyncService.MARGIN_DAYS);
        LocalDate to = from.plusDays(ClaimTrackingSyncService.MAX_SEARCH_DAYS - 1L);
        try {
            Map<String, JsonNode> results = indexByProvClaimNo(waseelClaimService.searchClaims(payerNphiesId, from, to));
            JsonNode result = results.get(key);
            if (result == null) {
                log.info("[CLAIM_REFRESH] Claim not in Waseel search claimId={} provClaimNo={} from={} to={} returned={}",
                        claim.getId(), claim.getProvClaimNo(), from, to, results.keySet());
            }
            return result;
        } catch (RestClientException ex) {
            log.warn("[CLAIM_REFRESH] Claim search failed claimId={} provClaimNo={}",
                    claim.getId(), claim.getProvClaimNo(), ex);
            return null;
        }
    }

    /**
     * The NPHIES id of the payer the claim was sent to. Older claims carry no insurance of their own,
     * so the encounter's insurance is used, as the registry search does.
     */
    private String payerNphiesId(ClaimRequest claim, PatientEncounter encounter) {
        Long patientInsuranceId = claim.getPatientInsuranceId() != null
                ? claim.getPatientInsuranceId()
                : encounter == null ? null : encounter.getPatientInsuranceId();
        if (patientInsuranceId == null) {
            return null;
        }
        return patientInsuranceRepository.findById(patientInsuranceId)
                .map(PatientInsurance::getPayerNphiesId)
                .filter(id -> !id.isBlank())
                .map(String::trim)
                .orElse(null);
    }

    private Map<String, JsonNode> indexByProvClaimNo(JsonNode searchResults) {
        Map<String, JsonNode> indexed = new HashMap<>();
        if (searchResults == null || !searchResults.isArray()) {
            return indexed;
        }
        for (JsonNode result : searchResults) {
            String key = provClaimNoKey(text(result.get("providerReferenceNo")));
            if (key != null) {
                indexed.put(key, result);
            }
        }
        return indexed;
    }

    private String provClaimNoKey(String provClaimNo) {
        return provClaimNo == null || provClaimNo.isBlank() ? null : provClaimNo.trim().toUpperCase(Locale.ROOT);
    }

    private boolean sameAmount(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
    }

    /**
     * Upload summary counts describe the whole file. A mixed file must not mark every claim rejected.
     * All-accepted and all-rejected files keep a single status.
     */
    public void applySummaryStatus(ClaimRequest claim, WaseelClaimUploadResponse summary) {
        if (claim == null || summary == null) {
            return;
        }

        int accepted = count(summary.noOfAcceptedClaims());
        int rejected = count(summary.noOfNotAcceptedClaims());

        if (rejected > 0 && accepted == 0) {
            claim.setStatus(ClaimStatus.REJECTED);
            claim.setOutcome("NOT_ACCEPTED");
            if (claim.getMessage() == null || claim.getMessage().isBlank()) {
                claim.setMessage(
                        "Waseel rejected "
                                + rejected
                                + " claim(s)"
                                + (claim.getUploadId() == null
                                        ? "."
                                        : " in upload " + claim.getUploadId() + ".")
                );
            }
            return;
        }

        if (accepted > 0 && rejected == 0) {
            claim.setStatus(ClaimStatus.ACCEPTED);
            claim.setOutcome("ACCEPTED");
            return;
        }

        if (accepted > 0 && rejected > 0) {
            claim.setStatus(ClaimStatus.SUBMITTED);
            claim.setOutcome("PARTIAL");
            claim.setMessage(
                    "Waseel accepted " + accepted + " and rejected " + rejected + " claim(s)."
            );
        }
    }

    private void applyIndividualStatus(
            ClaimRequest claim,
            JsonNode claimSearch,
            List<ClaimValidationError> errors,
            ClaimStatus statusBeforeSummary,
            Map<String, List<ClaimValidationError>> notAcceptedClaims
    ) {
        if (claim.getStatus() == ClaimStatus.FAILED) {
            return;
        }

        if ("PARTIAL".equals(claim.getOutcome()) && notAcceptedClaims != null && !notAcceptedClaims.isEmpty()) {
            List<ClaimValidationError> uploadErrors = uploadErrorsFor(notAcceptedClaims, claim.getProvClaimNo());
            if (!uploadErrors.isEmpty()) {
                claim.setStatus(ClaimStatus.REJECTED);
                claim.setOutcome("NOT_ACCEPTED");
                claim.setMessage(uploadErrors.get(0).message());
                return;
            }
            claim.setStatus(ClaimStatus.ACCEPTED);
            claim.setOutcome("ACCEPTED");
            claim.setMessage(null);
            claim.setValidationErrorsJson(toJson(List.of()));
            return;
        }

        if (!"PARTIAL".equals(claim.getOutcome())) {
            if (!errors.isEmpty()) {
                claim.setStatus(ClaimStatus.REJECTED);
                if (claim.getOutcome() == null || claim.getOutcome().isBlank()) {
                    claim.setOutcome("NOT_ACCEPTED");
                }
            }
            return;
        }

        ClaimStatus individual = classifyIndividualClaim(claimSearch, claim.getProvClaimNo());
        if (individual == ClaimStatus.ACCEPTED) {
            claim.setStatus(ClaimStatus.ACCEPTED);
            claim.setOutcome("ACCEPTED");
            claim.setMessage(null);
            claim.setValidationErrorsJson(toJson(List.of()));
            return;
        }

        if (individual == ClaimStatus.REJECTED || !errors.isEmpty()) {
            claim.setStatus(ClaimStatus.REJECTED);
            claim.setOutcome("NOT_ACCEPTED");
            if (errors.isEmpty()) {
                claim.setMessage("Waseel did not accept this claim.");
            }
            return;
        }

        if (statusBeforeSummary == ClaimStatus.ACCEPTED || statusBeforeSummary == ClaimStatus.REJECTED) {
            claim.setStatus(statusBeforeSummary);
            claim.setOutcome(statusBeforeSummary == ClaimStatus.ACCEPTED ? "ACCEPTED" : "NOT_ACCEPTED");
        }
    }

    private static BigDecimal firstNonNull(BigDecimal first, BigDecimal second) {
        return first != null ? first : second;
    }

    private BigDecimal decimal(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        String value = text(node);
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            log.warn("[CLAIM_REFRESH] Ignored non-numeric amount={}", value);
            return null;
        }
    }

    private Map<String, List<ClaimValidationError>> loadNotAcceptedClaims(Long uploadId, Long claimId) {
        TimedLookup cached = recentLookups.get(uploadId);
        if (cached != null && System.currentTimeMillis() - cached.atMillis() < 20_000L) {
            return cached.value();
        }
        Map<String, List<ClaimValidationError>> latest = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            try {
                latest = waseelClaimService.findNotAcceptedClaims(uploadId);
                if (latest != null && !latest.isEmpty()) {
                    recentLookups.put(uploadId, new TimedLookup(System.currentTimeMillis(), latest));
                    return latest;
                }
            } catch (RestClientException ex) {
                log.warn(
                        "[CLAIM_REFRESH] Upload claim details failed claimId={} uploadId={} attempt={}",
                        claimId,
                        uploadId,
                        attempt,
                        ex
                );
            }
            if (attempt < 4) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return latest;
                }
            }
        }
        recentLookups.put(uploadId, new TimedLookup(System.currentTimeMillis(), latest));
        return latest;
    }

    private record TimedLookup(long atMillis, Map<String, List<ClaimValidationError>> value) {
    }

    private List<ClaimValidationError> uploadErrorsFor(
            Map<String, List<ClaimValidationError>> notAcceptedClaims,
            String provClaimNo
    ) {
        if (notAcceptedClaims == null || provClaimNo == null || provClaimNo.isBlank()) {
            return List.of();
        }
        List<ClaimValidationError> matched = notAcceptedClaims.get(provClaimNo.trim().toUpperCase(Locale.ROOT));
        return matched == null ? List.of() : matched;
    }

    private ClaimStatus classifyIndividualClaim(JsonNode searchBody, String provClaimNo) {
        JsonNode claimNode = claimNode(searchBody, provClaimNo);
        if (claimNode == null) {
            return null;
        }

        String status = firstNonBlank(
                text(claimNode.get("status")),
                text(claimNode.get("claimStatus")),
                text(claimNode.get("outcome")),
                text(claimNode.get("disposition"))
        );
        if (status == null) {
            return null;
        }

        String normalized = status.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "");
        if (normalized.contains("notaccepted")
                || normalized.contains("notsaved")
                || normalized.contains("rejected")
                || normalized.contains("denied")) {
            return ClaimStatus.REJECTED;
        }
        if (normalized.contains("accepted")) {
            return ClaimStatus.ACCEPTED;
        }
        return null;
    }

    private JsonNode claimNode(JsonNode root, String provClaimNo) {
        if (root == null || root.isNull()) {
            return null;
        }

        if (root.isArray()) {
            JsonNode matched = null;
            for (JsonNode child : root) {
                if (matchesProvClaimNo(child, provClaimNo)) {
                    return child;
                }
                if (matched == null) {
                    matched = child;
                }
            }
            return root.size() == 1 ? matched : null;
        }

        if (!root.isObject()) {
            return null;
        }

        JsonNode claims = firstPresent(root, "claims", "content", "claimList");
        if (claims != null && claims.isArray()) {
            return claimNode(claims, provClaimNo);
        }

        JsonNode nested = firstPresent(root, "claim", "claimResponse", "data");
        if (nested != null && nested.isObject() && hasClaimIdentity(nested)) {
            return nested;
        }

        return root;
    }

    private boolean matchesProvClaimNo(JsonNode node, String provClaimNo) {
        if (node == null || provClaimNo == null || provClaimNo.isBlank()) {
            return false;
        }
        String value = firstNonBlank(
                text(node.get("provClaimNo")),
                text(node.get("provclaimno")),
                text(node.get("providerClaimNo"))
        );
        return provClaimNo.equalsIgnoreCase(value);
    }

    private boolean hasClaimIdentity(JsonNode node) {
        return text(node.get("status")) != null
                || text(node.get("claimStatus")) != null
                || text(node.get("provClaimNo")) != null
                || text(node.get("outcome")) != null;
    }

    private int count(Integer value) {
        return value == null ? 0 : value;
    }

    private void applyUploadSummary(ClaimRequest claim, WaseelClaimUploadResponse summary) {
        if (summary == null) {
            return;
        }
        claim.setUploadId(summary.uploadId() == null ? claim.getUploadId() : summary.uploadId());
        claim.setUploadName(summary.uploadName() == null ? claim.getUploadName() : summary.uploadName());
        if (summary.message() != null && !summary.message().isBlank()) {
            claim.setMessage(summary.message());
        }
        try {
            ObjectNode summaryNode = objectMapper.valueToTree(summary);
            keepSearchResults(summaryNode, claim.getResponseJson());
            claim.setResponseJson(objectMapper.writeValueAsString(summaryNode));
        } catch (JsonProcessingException ex) {
            log.warn("[CLAIM_REFRESH] Failed to serialize upload summary claimId={}", claim.getId(), ex);
        }
    }

    private List<ClaimValidationError> revalidateRequestJson(String requestJson) {
        try {
            JsonNode uploadNode = objectMapper.readTree(requestJson);
            JsonNode claimsNode = uploadNode.get("claims");
            if (claimsNode == null || !claimsNode.isArray() || claimsNode.isEmpty()) {
                return List.of();
            }
            return claimPayloadValidationService.validate(
                    objectMapper.treeToValue(claimsNode.get(0), com.dazzle.asklepios.integration.waseel.dto.claim.WaseelClaimRequest.class)
            );
        } catch (JsonProcessingException ex) {
            log.warn("[CLAIM_REFRESH] Failed to revalidate stored request JSON", ex);
            return List.of();
        }
    }

    private List<ClaimValidationError> readStoredValidationErrors(String validationErrorsJson) {
        if (validationErrorsJson == null || validationErrorsJson.isBlank()) {
            return List.of();
        }
        try {
            List<ClaimValidationError> parsed = objectMapper.readValue(
                    validationErrorsJson,
                    new TypeReference<>() {}
            );
            return parsed == null ? List.of() : parsed;
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private JsonNode firstPresent(JsonNode node, String... names) {
        for (String name : names) {
            if (node.has(name) && !node.get(name).isNull()) {
                return node.get(name);
            }
        }
        return null;
    }

    private String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText(null);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private List<ClaimValidationError> dedupeErrors(List<ClaimValidationError> errors) {
        Set<String> seen = new LinkedHashSet<>();
        List<ClaimValidationError> deduped = new ArrayList<>();
        for (ClaimValidationError error : errors) {
            if (error == null) {
                continue;
            }
            String key = (error.code() == null ? "" : error.code())
                    + "|"
                    + (error.message() == null ? "" : error.message());
            if (seen.add(key)) {
                deduped.add(error);
            }
        }
        return deduped;
    }

    /** The upload summary replaces the stored response; the claim search results already stored stay with it. */
    private void keepSearchResults(ObjectNode summaryNode, String existing) throws JsonProcessingException {
        if (existing == null || existing.isBlank()) {
            return;
        }
        JsonNode existingNode = objectMapper.readTree(existing);
        for (String key : List.of(CLAIM_SEARCH_KEY, REGISTRY_SEARCH_KEY)) {
            if (existingNode.has(key)) {
                summaryNode.set(key, existingNode.get(key));
            }
        }
    }

    private String mergeResponseJson(String existing, String key, String searchBody) {
        if (searchBody == null || searchBody.isBlank()) {
            return existing;
        }
        try {
            JsonNode searchNode = objectMapper.readTree(searchBody);
            if (existing == null || existing.isBlank()) {
                return objectMapper.writeValueAsString(searchNode);
            }
            JsonNode existingNode = objectMapper.readTree(existing);
            if (existingNode.isObject()) {
                var merged = objectMapper.createObjectNode();
                merged.setAll((ObjectNode) existingNode);
                merged.set(key, searchNode);
                return objectMapper.writeValueAsString(merged);
            }
            return objectMapper.writeValueAsString(searchNode);
        } catch (JsonProcessingException ex) {
            return searchBody;
        }
    }

    private String toJson(List<ClaimValidationError> errors) {
        try {
            return objectMapper.writeValueAsString(errors);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize claim validation errors", ex);
        }
    }
}
