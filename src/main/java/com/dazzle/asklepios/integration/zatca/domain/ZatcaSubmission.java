package com.dazzle.asklepios.integration.zatca.domain;

import com.dazzle.asklepios.domain.AbstractAuditingEntity;
import com.dazzle.asklepios.integration.zatca.domain.enumeration.ZatcaSubmissionStatus;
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

/** One attempt to send a financial document to ZATCA, with what was sent and what the EAPI answered. */
@Entity
@Table(name = "zatca_submission")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ZatcaSubmission extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "financial_document_id", nullable = false)
    private Long financialDocumentId;

    @Column(name = "claim_request_id")
    private Long claimRequestId;

    @Column(name = "e_invoice_type", nullable = false)
    private Integer eInvoiceType;

    @Column(name = "doc_num", nullable = false, length = 100)
    private String docNum;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ZatcaSubmissionStatus status;

    @Column(name = "uuid", length = 100)
    private String uuid;

    @Column(name = "icv", length = 50)
    private String icv;

    @Column(name = "invoice_hash", length = 200)
    private String invoiceHash;

    @Column(name = "signed_status", length = 30)
    private String signedStatus;

    @Column(name = "qr_code", columnDefinition = "TEXT")
    private String qrCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "request_json", columnDefinition = "TEXT")
    private String requestJson;

    @Column(name = "response_json", columnDefinition = "TEXT")
    private String responseJson;
}
