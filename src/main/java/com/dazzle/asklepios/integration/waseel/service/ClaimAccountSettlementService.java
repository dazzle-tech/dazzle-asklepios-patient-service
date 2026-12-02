package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.ClaimItem;
import com.dazzle.asklepios.domain.ClaimRequest;
import com.dazzle.asklepios.domain.FinancialDocument;
import com.dazzle.asklepios.domain.FinancialDocumentItem;
import com.dazzle.asklepios.domain.FinancialDocumentItemStatus;
import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentItemAdjustmentAction;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentStatus;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentSubtype;
import com.dazzle.asklepios.domain.enumeration.FinancialDocumentType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimAccountSettlementRequest;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimAccountSettlementResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimItemDecisionDetailResponse;
import com.dazzle.asklepios.integration.waseel.dto.claim.ClaimShortfallLineResponse;
import com.dazzle.asklepios.repository.ClaimItemRepository;
import com.dazzle.asklepios.repository.ClaimRequestRepository;
import com.dazzle.asklepios.repository.FinancialDocumentItemRepository;
import com.dazzle.asklepios.repository.FinancialDocumentRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.service.FinancialDocumentNumberAssignmentService;
import com.dazzle.asklepios.service.FinancialDocumentStatusService;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Settles a claim's account once the payer has decided it, item by item.
 * The approved amount of each item is recorded as paid by the insurance on the claim invoice. The part the
 * payer did not approve is credited off the claim invoice, and the user chooses for each item who carries it:
 * the patient (added to the patient invoice as a debit note, collected like any invoice balance) or the hospital
 * (written off).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClaimAccountSettlementService {

    private static final String ENTITY_NAME = "claimAccountSettlement";
    private static final int MONEY_SCALE = 2;
    private static final String SETTLEMENT_REASON = "Claim account settlement";

    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimItemRepository claimItemRepository;
    private final FinancialDocumentRepository financialDocumentRepository;
    private final FinancialDocumentItemRepository financialDocumentItemRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final ClaimAccountPermission claimAccountPermission;
    private final FinancialDocumentNumberAssignmentService documentNumberAssignmentService;
    private final FinancialDocumentStatusService financialDocumentStatusService;
    private final ClaimWaseelResponseLogService claimWaseelResponseLogService;
    private final ClaimItemDecisionDetailBuilder claimItemDecisionDetailBuilder;

    @Transactional(readOnly = true)
    public ClaimAccountSettlementResponse preview(Long claimId) {
        ClaimRequest claim = claimRequestRepository.findById(claimId)
                .orElseThrow(() -> claimNotFound(claimId));
        List<SettlementLine> lines = settlementLines(claim);
        String blockedReason = blockedReason(claim, lines);
        if (blockedReason == null && !claimAccountPermission.currentUserCanSettle()) {
            blockedReason = ClaimAccountPermission.PERMISSION_DENIED;
        }
        return toResponse(claim, lines, blockedReason);
    }

    /** How one item of the claim settles, with the Waseel response its decision came from. */
    @Transactional(readOnly = true)
    public ClaimItemDecisionDetailResponse itemDetail(Long claimId, Long claimItemId) {
        ClaimRequest claim = claimRequestRepository.findById(claimId)
                .orElseThrow(() -> claimNotFound(claimId));
        SettlementLine line = settlementLines(claim).stream()
                .filter(candidate -> claimItemId.equals(candidate.claimItem().getId()))
                .findFirst()
                .orElseThrow(() -> new NotFoundAlertException(
                        "Claim item not found with id " + claimItemId,
                        ENTITY_NAME,
                        "claimItem.notfound"
                ));
        return claimItemDecisionDetailBuilder.build(
                line.claimItem(),
                line.invoiceItem(),
                line.claimed(),
                line.approved(),
                line.shortfall(),
                claimWaseelResponseLogService.decisionResponse(claim).orElse(null)
        );
    }

    /**
     * Settles the chosen items of the claim; the others stay open for a later settlement. The approved amount of
     * every chosen item is recorded as paid by the insurance, and the unapproved part of the chosen items moves in
     * one credit note off the claim invoice, with one debit note on the patient invoice for the part the patient
     * carries. A settled item is final. The claim is settled once every item is.
     */
    @Transactional
    public ClaimAccountSettlementResponse settle(Long claimId, ClaimAccountSettlementRequest request) {
        String login = claimAccountPermission.requireCanSettle();

        ClaimRequest claim = claimRequestRepository.findWithLockById(claimId)
                .orElseThrow(() -> claimNotFound(claimId));
        String claimBlockedReason = ClaimAccountSettlementRules.blockedReason(claim);
        if (claimBlockedReason != null) {
            throw new BadRequestAlertException(claimBlockedReason, ENTITY_NAME, "claim.notSettleable");
        }
        FinancialDocument claimInvoice = loadClaimInvoice(claim);
        List<SettlementLine> lines = settlementLines(claim);
        Map<Long, ClaimAccountSettlementRequest.ItemSettlement> requested = requestedItems(request);
        List<SettlementLine> chosen = chosenLines(lines, requested);

        Instant settledAt = Instant.now();
        List<SettlementLine> shortfallLines = chosen.stream().filter(SettlementLine::hasShortfall).toList();
        settleItems(chosen, requested, login, settledAt);
        recordInsurancePayment(chosen);
        if (!shortfallLines.isEmpty()) {
            moveShortfall(claim, claimInvoice, shortfallLines);
        }
        refreshStatus(claimInvoice);

        boolean accountSettled = lines.stream().allMatch(SettlementLine::settled);
        if (accountSettled) {
            closeAccount(claim, lines, login, settledAt);
        }

        log.info(
                "[CLAIM_ACCOUNT_SETTLEMENT] claimId={} invoiceId={} items={} shortfall={} accountSettled={} by={}",
                claim.getId(),
                claimInvoice.getId(),
                chosen.stream().map(line -> line.claimItem().getSequence()).toList(),
                shortfallTotal(shortfallLines),
                accountSettled,
                login
        );
        return toResponse(claim, lines, blockedReason(claim, lines));
    }

    private static Map<Long, ClaimAccountSettlementRequest.ItemSettlement> requestedItems(
            ClaimAccountSettlementRequest request
    ) {
        Map<Long, ClaimAccountSettlementRequest.ItemSettlement> requested = request == null || request.items() == null
                ? Map.of()
                : request.items().stream()
                        .filter(item -> item != null && item.claimItemId() != null)
                        .collect(Collectors.toMap(
                                ClaimAccountSettlementRequest.ItemSettlement::claimItemId,
                                Function.identity(),
                                (first, second) -> second
                        ));
        if (requested.isEmpty()) {
            throw new BadRequestAlertException("Choose the items to settle.", ENTITY_NAME, "items.required");
        }
        return requested;
    }

    /** The requested lines, each checked: open, decided by the payer, and with a carrier for its difference. */
    private static List<SettlementLine> chosenLines(
            List<SettlementLine> lines,
            Map<Long, ClaimAccountSettlementRequest.ItemSettlement> requested
    ) {
        List<SettlementLine> chosen = lines.stream()
                .filter(line -> requested.containsKey(line.claimItem().getId()))
                .toList();
        if (chosen.size() != requested.size()) {
            throw new BadRequestAlertException("Some chosen items are not on this claim.", ENTITY_NAME, "items.unknown");
        }
        for (SettlementLine line : chosen) {
            Integer sequence = line.claimItem().getSequence();
            if (line.settled()) {
                throw new BadRequestAlertException(
                        "Item " + sequence + " is already settled.", ENTITY_NAME, "item.settled");
            }
            String reason = line.blockedReason();
            if (reason != null) {
                throw new BadRequestAlertException("Item " + sequence + ": " + reason, ENTITY_NAME, "item.notSettleable");
            }
            if (line.hasShortfall() && requested.get(line.claimItem().getId()).responsibility() == null) {
                throw new BadRequestAlertException(
                        "Choose who carries the difference of item " + sequence + ".",
                        ENTITY_NAME,
                        "responsibility.required"
                );
            }
        }
        return chosen;
    }

    /** Records each chosen item's difference, who carries it, and who settled it. */
    private void settleItems(
            List<SettlementLine> chosen,
            Map<Long, ClaimAccountSettlementRequest.ItemSettlement> requested,
            String login,
            Instant settledAt
    ) {
        for (SettlementLine line : chosen) {
            ClaimItem item = line.claimItem();
            boolean hasShortfall = line.hasShortfall();
            item.setShortfallAmount(line.shortfall());
            item.setShortfallResponsibility(hasShortfall ? requested.get(item.getId()).responsibility() : null);
            item.setSettledAt(settledAt);
            item.setSettledBy(login);
        }
        claimItemRepository.saveAll(chosen.stream().map(SettlementLine::claimItem).toList());
    }

    /** Every item is settled: the claim account is closed and its tax invoice can go to ZATCA. */
    private void closeAccount(ClaimRequest claim, List<SettlementLine> lines, String login, Instant settledAt) {
        claim.setSettledAt(settledAt);
        claim.setSettledBy(login);
        claim.setSettledPatientDebt(shortfallTotal(lines.stream()
                .filter(line -> line.claimItem().getShortfallResponsibility() == ClaimShortfallResponsibility.PATIENT)
                .toList()));
        claim.setSettlementResponseLogId(claimWaseelResponseLogService.latestId(claim.getId()).orElse(null));
        claimRequestRepository.save(claim);
    }

    /** The claim items with their invoice line and payer decision, in claim order. */
    private List<SettlementLine> settlementLines(ClaimRequest claim) {
        Map<Long, FinancialDocumentItem> invoiceItems = financialDocumentItemRepository
                .findByDocument_Id(claim.getFinancialDocumentId())
                .stream()
                .collect(Collectors.toMap(FinancialDocumentItem::getId, Function.identity()));

        return claimItemRepository.findByClaimRequestIdOrderBySequenceAsc(claim.getId())
                .stream()
                .map(item -> new SettlementLine(
                        item,
                        item.getFinancialDocumentItemId() == null
                                ? null
                                : invoiceItems.get(item.getFinancialDocumentItemId())
                ))
                .toList();
    }

    /** Why nothing can be settled now, or null when at least one open item can. */
    private String blockedReason(ClaimRequest claim, List<SettlementLine> lines) {
        String reason = ClaimAccountSettlementRules.blockedReason(claim);
        if (reason != null) {
            return reason;
        }
        if (lines.isEmpty()) {
            return "The claim has no items.";
        }
        if (lines.stream().noneMatch(SettlementLine::settleable)) {
            return "No open item can be settled now. See the reason on each item.";
        }
        return null;
    }

    private void recordInsurancePayment(List<SettlementLine> lines) {
        for (SettlementLine line : lines) {
            FinancialDocumentItem item = line.invoiceItem();
            BigDecimal insurancePaid = money(item.getInsurancePaidAmount()).add(line.approved());
            item.setInsurancePaidAmount(insurancePaid);
            item.setInsuranceRemainingAmount(money(null));
            item.setPaidAmount(insurancePaid);
            item.setRemainingAmount(money(null));
            item.setStatus(FinancialDocumentItemStatus.PAID);
        }
        financialDocumentItemRepository.saveAll(lines.stream().map(SettlementLine::invoiceItem).toList());
    }

    /**
     * Credits every unapproved amount off the claim invoice. The part the patient carries is added to the
     * patient invoice of the visit; the rest is the hospital's write-off.
     */
    private void moveShortfall(ClaimRequest claim, FinancialDocument claimInvoice, List<SettlementLine> shortfallLines) {
        Long facilityId = patientEncounterRepository.findById(claim.getEncounterId())
                .map(PatientEncounter::getFacilityId)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Encounter not found with id " + claim.getEncounterId(),
                        ENTITY_NAME,
                        "encounter.notfound"
                ));
        String reason = SETTLEMENT_REASON + " - claim " + claim.getId();

        List<FinancialDocumentItem> noteItems = new ArrayList<>();
        FinancialDocument creditNote = saveNote(
                claimInvoice,
                FinancialDocumentType.CREDIT_NOTE,
                shortfallTotal(shortfallLines),
                reason,
                facilityId
        );
        shortfallLines.forEach(line -> noteItems.add(noteItem(
                creditNote,
                line,
                FinancialDocumentItemAdjustmentAction.PARTIAL_CREDIT,
                line.invoiceItem().getId()
        )));

        List<SettlementLine> patientLines = shortfallLines.stream()
                .filter(line -> line.claimItem().getShortfallResponsibility() == ClaimShortfallResponsibility.PATIENT)
                .toList();
        FinancialDocument patientInvoice = null;
        if (!patientLines.isEmpty()) {
            patientInvoice = loadPatientInvoice(claim);
            FinancialDocument debitNote = saveNote(
                    patientInvoice,
                    FinancialDocumentType.DEBIT_NOTE,
                    shortfallTotal(patientLines),
                    reason,
                    facilityId
            );
            patientLines.forEach(line -> noteItems.add(noteItem(
                    debitNote,
                    line,
                    FinancialDocumentItemAdjustmentAction.INCREASE,
                    null
            )));
        }
        financialDocumentItemRepository.saveAll(noteItems);
        if (patientInvoice != null) {
            refreshStatus(patientInvoice);
        }
    }

    private FinancialDocument loadClaimInvoice(ClaimRequest claim) {
        FinancialDocument invoice = financialDocumentRepository.findById(claim.getFinancialDocumentId())
                .orElseThrow(() -> new NotFoundAlertException(
                        "Claim invoice not found with id " + claim.getFinancialDocumentId(),
                        ENTITY_NAME,
                        "invoice.notfound"
                ));
        if (invoice.getDocumentSubtype() != FinancialDocumentSubtype.INSURANCE_CLAIM
                || invoice.getStatus() == FinancialDocumentStatus.CANCELLED) {
            throw new BadRequestAlertException(
                    "The claim invoice is not an active insurance claim invoice.",
                    ENTITY_NAME,
                    "invoice.notInsuranceClaim"
            );
        }
        return invoice;
    }

    private FinancialDocument loadPatientInvoice(ClaimRequest claim) {
        return financialDocumentRepository
                .findFirstByEncounterIdAndDocumentTypeAndDocumentSubtypeOrderByIdDesc(
                        claim.getEncounterId(),
                        FinancialDocumentType.INVOICE,
                        FinancialDocumentSubtype.PATIENT
                )
                .filter(invoice -> invoice.getStatus() != FinancialDocumentStatus.CANCELLED)
                .orElseThrow(() -> new BadRequestAlertException(
                        "The visit has no patient invoice to carry the patient's part.",
                        ENTITY_NAME,
                        "patientInvoice.notfound"
                ));
    }

    private FinancialDocument saveNote(
            FinancialDocument invoice,
            FinancialDocumentType documentType,
            BigDecimal amount,
            String reason,
            Long facilityId
    ) {
        FinancialDocument note = FinancialDocument.builder()
                .documentType(documentType)
                .documentSubtype(invoice.getDocumentSubtype())
                .documentNumber(documentNumberAssignmentService.requireNextDocumentNumber(
                        facilityId,
                        documentType,
                        LocalDate.now()
                ))
                .parentDocumentId(invoice.getId())
                .patientId(invoice.getPatientId())
                .encounterId(invoice.getEncounterId())
                .totalAmount(amount)
                .currency(invoice.getCurrency())
                .adjustmentReason(reason)
                .status(FinancialDocumentStatus.ISSUED)
                .createdDate(Instant.now())
                .build();
        return financialDocumentRepository.save(note);
    }

    /**
     * Debit note lines carry no charge line: the amount is new patient debt, not a change to a service,
     * so payment sync never pushes it back into the billing workspace.
     */
    private FinancialDocumentItem noteItem(
            FinancialDocument note,
            SettlementLine line,
            FinancialDocumentItemAdjustmentAction action,
            Long parentDocumentItemId
    ) {
        boolean insuranceSide = note.getDocumentSubtype() == FinancialDocumentSubtype.INSURANCE_CLAIM;
        BigDecimal amount = line.shortfall();
        FinancialDocumentItem source = line.invoiceItem();
        return FinancialDocumentItem.builder()
                .document(note)
                .patientServiceProductId(source.getPatientServiceProductId())
                .parentDocumentItemId(parentDocumentItemId)
                .itemCode(source.getItemCode())
                .itemDescription(source.getItemDescription())
                .adjustmentAction(action)
                .quantity(1L)
                .unitPrice(amount)
                .grossAmount(amount)
                .discountAmount(money(null))
                .taxAmount(money(null))
                .netAmount(amount)
                .patientShareAmount(insuranceSide ? money(null) : amount)
                .insuranceShareAmount(insuranceSide ? amount : money(null))
                .paidAmount(money(null))
                .remainingAmount(amount)
                .insurancePaidAmount(money(null))
                .insuranceRemainingAmount(insuranceSide ? amount : money(null))
                .status(FinancialDocumentItemStatus.PENDING)
                .currency(note.getCurrency())
                .build();
    }

    private void refreshStatus(FinancialDocument invoice) {
        invoice.setStatus(financialDocumentStatusService.calculate(invoice.getId()));
        financialDocumentRepository.save(invoice);
    }

    /** What the insurance still owes on all the patient's active insurance claim invoices. */
    private BigDecimal patientInsuranceBalance(Long patientId) {
        List<Long> claimInvoiceIds = financialDocumentRepository
                .findAllByPatientIdAndDocumentTypeOrderByCreatedDateDesc(patientId, FinancialDocumentType.INVOICE)
                .stream()
                .filter(invoice -> invoice.getDocumentSubtype() == FinancialDocumentSubtype.INSURANCE_CLAIM)
                .filter(invoice -> invoice.getStatus() != FinancialDocumentStatus.CANCELLED)
                .map(FinancialDocument::getId)
                .toList();
        return claimInvoiceIds.isEmpty()
                ? money(null)
                : financialDocumentItemRepository.findByDocument_IdIn(claimInvoiceIds)
                        .stream()
                        .map(ClaimAccountSettlementService::insuranceRemaining)
                        .reduce(money(null), BigDecimal::add);
    }

    private static BigDecimal insuranceRemaining(FinancialDocumentItem item) {
        if (item.getInsuranceRemainingAmount() != null) {
            return money(item.getInsuranceRemainingAmount());
        }
        return money(item.getInsuranceShareAmount())
                .subtract(money(item.getInsurancePaidAmount()))
                .max(money(null));
    }

    private ClaimAccountSettlementResponse toResponse(
            ClaimRequest claim,
            List<SettlementLine> lines,
            String blockedReason
    ) {
        List<ClaimShortfallLineResponse> lineResponses = lines.stream().map(SettlementLine::toResponse).toList();
        return new ClaimAccountSettlementResponse(
                claim.getId(),
                claim.getWaseelStatus(),
                money(claim.getTotalNet()),
                patientInsuranceBalance(claim.getPatientId()),
                claimedTotal(lines.stream().filter(line -> !line.settled()).toList()),
                total(lineResponses, ClaimShortfallLineResponse::approvedAmount),
                total(lineResponses, ClaimShortfallLineResponse::shortfallAmount),
                sumFor(lineResponses, ClaimShortfallResponsibility.PATIENT),
                sumFor(lineResponses, ClaimShortfallResponsibility.HOSPITAL),
                lineResponses,
                claim.getSettledAt(),
                claim.getSettledBy(),
                claim.getSettlementResponseLogId(),
                blockedReason == null,
                blockedReason
        );
    }

    private NotFoundAlertException claimNotFound(Long claimId) {
        return new NotFoundAlertException("Claim not found with id " + claimId, ENTITY_NAME, "claim.notfound");
    }

    private static BigDecimal shortfallTotal(List<SettlementLine> lines) {
        return lines.stream().map(SettlementLine::shortfall).filter(Objects::nonNull).reduce(money(null), BigDecimal::add);
    }

    private static BigDecimal claimedTotal(List<SettlementLine> lines) {
        return lines.stream().map(SettlementLine::claimed).reduce(money(null), BigDecimal::add);
    }

    private static BigDecimal total(
            List<ClaimShortfallLineResponse> lines,
            Function<ClaimShortfallLineResponse, BigDecimal> amount
    ) {
        return lines.stream().map(amount).filter(Objects::nonNull).reduce(money(null), BigDecimal::add);
    }

    private static BigDecimal sumFor(List<ClaimShortfallLineResponse> lines, ClaimShortfallResponsibility responsibility) {
        return total(
                lines.stream().filter(line -> line.responsibility() == responsibility).toList(),
                ClaimShortfallLineResponse::shortfallAmount
        );
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * One claim item with its line on the claim invoice. Before settlement the claimed amount is what the
     * insurance still owes on that line; once settled it is the approved amount plus the recorded shortfall.
     */
    private record SettlementLine(ClaimItem claimItem, FinancialDocumentItem invoiceItem) {

        /**
         * What the payer approved for the item, on the same basis as the invoice line's insurance share it is
         * compared with and paid against: the benefit plus VAT at the line's own rate ({@link ClaimItemVat}).
         * Null while the payer has not decided the item. A rejected item is approved for nothing.
         */
        BigDecimal approved() {
            if (claimItem.getApprovedAmount() != null) {
                BigDecimal benefit = money(claimItem.getApprovedAmount());
                return benefit.add(ClaimItemVat.on(benefit, invoiceItem));
            }
            return claimItem.getWaseelStatus() == WaseelClaimStatus.REJECTED ? money(null) : null;
        }

        boolean settled() {
            return claimItem.getSettledAt() != null;
        }

        /** Why this open item cannot be settled now, or null when it can. Null for a settled item. */
        String blockedReason() {
            if (settled()) {
                return null;
            }
            if (approved() == null) {
                return "The payer has not decided this item yet. Refresh the claim first.";
            }
            if (invoiceItem == null) {
                return "The item is not linked to a line of the claim invoice.";
            }
            if (approved().compareTo(claimed()) > 0) {
                return "The approved amount is higher than the item's insurance balance.";
            }
            return null;
        }

        boolean settleable() {
            return !settled() && blockedReason() == null;
        }

        BigDecimal claimed() {
            if (settled()) {
                return money(approved()).add(money(claimItem.getShortfallAmount()));
            }
            return invoiceItem == null ? money(claimItem.getPayerShare()) : insuranceRemaining(invoiceItem);
        }

        BigDecimal shortfall() {
            return approved() == null ? null : claimed().subtract(approved()).max(money(null));
        }

        boolean hasShortfall() {
            BigDecimal shortfall = shortfall();
            return shortfall != null && shortfall.signum() > 0;
        }

        ClaimShortfallLineResponse toResponse() {
            return new ClaimShortfallLineResponse(
                    claimItem.getId(),
                    claimItem.getSequence(),
                    claimItem.getItemCode(),
                    claimItem.getItemDescription(),
                    claimItem.getWaseelStatus(),
                    WaseelClaimStatus.labelOf(claimItem.getWaseelStatus()),
                    claimed(),
                    approved(),
                    shortfall(),
                    claimItem.getDecisionReason(),
                    settleable() && hasShortfall(),
                    claimItem.getShortfallResponsibility(),
                    settleable(),
                    blockedReason(),
                    claimItem.getSettledAt(),
                    claimItem.getSettledBy()
            );
        }
    }
}
