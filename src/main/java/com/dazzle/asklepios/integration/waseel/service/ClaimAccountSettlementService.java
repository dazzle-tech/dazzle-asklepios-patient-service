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
    private static final String PRICE_ADJUSTED_REASON = "Price adjusted by the payer";

    private final ClaimRequestRepository claimRequestRepository;
    private final ClaimItemRepository claimItemRepository;
    private final FinancialDocumentRepository financialDocumentRepository;
    private final FinancialDocumentItemRepository financialDocumentItemRepository;
    private final PatientEncounterRepository patientEncounterRepository;
    private final ClaimAccountPermission claimAccountPermission;
    private final FinancialDocumentNumberAssignmentService documentNumberAssignmentService;
    private final FinancialDocumentStatusService financialDocumentStatusService;
    private final ClaimWaseelResponseLogService claimWaseelResponseLogService;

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

    @Transactional
    public ClaimAccountSettlementResponse settle(Long claimId, ClaimAccountSettlementRequest request) {
        String login = claimAccountPermission.requireCanSettle();

        ClaimRequest claim = claimRequestRepository.findWithLockById(claimId)
                .orElseThrow(() -> claimNotFound(claimId));
        FinancialDocument claimInvoice = loadClaimInvoice(claim);
        List<SettlementLine> lines = settlementLines(claim);

        String blockedReason = blockedReason(claim, lines);
        if (blockedReason != null) {
            throw new BadRequestAlertException(blockedReason, ENTITY_NAME, "claim.notSettleable");
        }
        assignResponsibilities(lines, request);

        recordInsurancePayment(lines);
        List<SettlementLine> shortfallLines = lines.stream().filter(SettlementLine::hasShortfall).toList();
        if (!shortfallLines.isEmpty()) {
            moveShortfall(claim, claimInvoice, shortfallLines);
        }
        refreshStatus(claimInvoice);

        BigDecimal patientDebt = shortfallTotal(shortfallLines.stream()
                .filter(line -> line.claimItem().getShortfallResponsibility() == ClaimShortfallResponsibility.PATIENT)
                .toList());
        claim.setSettledAt(Instant.now());
        claim.setSettledBy(login);
        claim.setSettledPatientDebt(patientDebt);
        claim.setSettlementResponseLogId(claimWaseelResponseLogService.latestId(claim.getId()).orElse(null));
        claimRequestRepository.save(claim);

        log.info(
                "[CLAIM_ACCOUNT_SETTLEMENT] claimId={} invoiceId={} waseelStatus={} shortfall={} patientDebt={} by={}",
                claim.getId(),
                claimInvoice.getId(),
                claim.getWaseelStatus(),
                shortfallTotal(shortfallLines),
                patientDebt,
                login
        );
        return toResponse(claim, lines, null);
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

    private String blockedReason(ClaimRequest claim, List<SettlementLine> lines) {
        String reason = ClaimAccountSettlementRules.blockedReason(claim);
        if (reason != null) {
            return reason;
        }
        if (lines.isEmpty()) {
            return "The claim has no items.";
        }
        for (SettlementLine line : lines) {
            Integer sequence = line.claimItem().getSequence();
            if (line.approved() == null) {
                return "Waseel has not returned the decision of item " + sequence + " yet. Refresh the claim first.";
            }
            if (line.invoiceItem() == null) {
                return "Item " + sequence + " is not linked to a line of the claim invoice.";
            }
            if (line.approved().compareTo(line.claimed()) > 0) {
                return "The approved amount of item " + sequence + " is higher than its insurance balance.";
            }
        }
        if (claimedTotal(lines).signum() <= 0) {
            return "Nothing is left on the insurance for this visit.";
        }
        return null;
    }

    private void assignResponsibilities(List<SettlementLine> lines, ClaimAccountSettlementRequest request) {
        Map<Long, ClaimShortfallResponsibility> choices = request == null || request.choices() == null
                ? Map.of()
                : request.choices().stream()
                        .filter(choice -> choice.claimItemId() != null && choice.responsibility() != null)
                        .collect(Collectors.toMap(
                                ClaimAccountSettlementRequest.ShortfallChoice::claimItemId,
                                ClaimAccountSettlementRequest.ShortfallChoice::responsibility,
                                (first, second) -> second
                        ));

        for (SettlementLine line : lines) {
            BigDecimal shortfall = line.shortfall();
            line.claimItem().setShortfallAmount(shortfall);
            if (shortfall.signum() <= 0) {
                continue;
            }
            ClaimShortfallResponsibility responsibility = choices.get(line.claimItem().getId());
            if (responsibility == null) {
                throw new BadRequestAlertException(
                        "Choose who carries the unapproved amount of item " + line.claimItem().getSequence() + ".",
                        ENTITY_NAME,
                        "responsibility.required"
                );
            }
            line.claimItem().setShortfallResponsibility(responsibility);
        }
        claimItemRepository.saveAll(lines.stream().map(SettlementLine::claimItem).toList());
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
                claim.getSettledAt() == null ? claimedTotal(lines) : money(null),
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

        /** Null while the payer has not decided the item. A rejected item is approved for nothing. */
        BigDecimal approved() {
            if (claimItem.getApprovedAmount() != null) {
                return money(claimItem.getApprovedAmount());
            }
            return claimItem.getWaseelStatus() == WaseelClaimStatus.REJECTED ? money(null) : null;
        }

        BigDecimal claimed() {
            if (claimItem.getShortfallAmount() != null) {
                return money(approved()).add(claimItem.getShortfallAmount());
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
                    claimed(),
                    approved(),
                    shortfall(),
                    reason(),
                    claimItem.getShortfallAmount() == null && hasShortfall(),
                    claimItem.getShortfallResponsibility()
            );
        }

        /** The payer's reason; an approved item cut without one was repriced by the payer. */
        String reason() {
            if (claimItem.getDecisionReason() != null) {
                return claimItem.getDecisionReason();
            }
            return hasShortfall() ? PRICE_ADJUSTED_REASON : null;
        }
    }
}
