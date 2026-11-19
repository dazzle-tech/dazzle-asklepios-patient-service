package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimSubType;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "claim_request")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClaimRequest extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "patient_id", nullable = false)
    private Long patientId;

    @Column(name = "encounter_id", nullable = false)
    private Long encounterId;

    @Column(name = "financial_document_id", nullable = false)
    private Long financialDocumentId;

    @Column(name = "pre_authorization_id")
    private Long preAuthorizationId;

    @Column(name = "patient_insurance_id")
    private Long patientInsuranceId;

    @Column(name = "upload_name", length = 200)
    private String uploadName;

    @Column(name = "upload_id")
    private Long uploadId;

    @Column(name = "prov_claim_no", length = 200)
    private String provClaimNo;

    @Column(name = "claim_reference", length = 200)
    private String claimReference;

    @Column(name = "pre_auth_ref_no", length = 500)
    private String preAuthRefNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_type", length = 50)
    private WaseelClaimType claimType;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_sub_type", length = 50)
    private WaseelClaimSubType claimSubType;

    @Column(name = "approval_response_id")
    private Long approvalResponseId;

    @Column(name = "total_net", precision = 19, scale = 2)
    private BigDecimal totalNet;

    /**
     * Amount the insurance approved, as returned by Waseel. It can be lower than {@code totalNet}
     * when only part of the claim is approved. Nothing is recalculated from it.
     */
    @Column(name = "approved_amount", precision = 19, scale = 2)
    private BigDecimal approvedAmount;

    /** Payer decision as Waseel's claim search reports it. */
    @Enumerated(EnumType.STRING)
    @Column(name = "waseel_status", length = 50)
    private WaseelClaimStatus waseelStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private ClaimStatus status;

    @Column(name = "outcome", length = 100)
    private String outcome;

    @Column(name = "message", columnDefinition = "TEXT")
    private String message;

    @Column(name = "request_json", columnDefinition = "TEXT")
    private String requestJson;

    @Column(name = "response_json", columnDefinition = "TEXT")
    private String responseJson;

    @Column(name = "validation_errors_json", columnDefinition = "TEXT")
    private String validationErrorsJson;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    /**
     * Statement number, format SET-{sequence}.
     * New invoices receive it when they are grouped, before submission.
     * Older accepted claims keep the number assigned after Waseel accepted them.
     * A rejected invoice is cleared so it can join a new statement.
     */
    @Column(name = "settlement_no", length = 50)
    private String settlementNo;

    /**
     * When the account was settled after the payer decision: the approved amount was taken off
     * the insurance balance and any unapproved part moved to the patient as debt.
     */
    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "settled_by", length = 50)
    private String settledBy;

    /** Unapproved part of the visit insurance balance that moved to the patient when the account was settled. */
    @Column(name = "settled_patient_debt", precision = 19, scale = 2)
    private BigDecimal settledPatientDebt;

    /** The logged Waseel response whose decision the settlement was based on. */
    @Column(name = "settlement_response_log_id")
    private Long settlementResponseLogId;
}
