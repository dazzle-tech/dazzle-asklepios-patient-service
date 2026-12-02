package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimShortfallResponsibility;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.WaseelClaimStatus;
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
@Table(name = "claim_item")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClaimItem extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_request_id", nullable = false)
    private Long claimRequestId;

    @Column(name = "sequence", nullable = false)
    private Integer sequence;

    @Column(name = "patient_service_product_id")
    private Long patientServiceProductId;

    @Column(name = "financial_document_item_id")
    private Long financialDocumentItemId;

    @Column(name = "billing_charge_line_id")
    private Long billingChargeLineId;

    @Column(name = "item_type", length = 50)
    private String itemType;

    @Column(name = "item_code", length = 100)
    private String itemCode;

    @Column(name = "item_description", length = 500)
    private String itemDescription;

    @Column(name = "invoice_no", length = 100)
    private String invoiceNo;

    @Column(name = "quantity", precision = 19, scale = 4)
    private BigDecimal quantity;

    @Column(name = "unit_price", precision = 19, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "net", precision = 19, scale = 2)
    private BigDecimal net;

    @Column(name = "patient_share", precision = 19, scale = 2)
    private BigDecimal patientShare;

    @Column(name = "payer_share", precision = 19, scale = 2)
    private BigDecimal payerShare;

    /** Payer decision on this item, from Waseel's claim search (itemList, matched by sequence). */
    @Enumerated(EnumType.STRING)
    @Column(name = "waseel_status", length = 50)
    private WaseelClaimStatus waseelStatus;

    /** Amount the payer approved for this item (adjudications.benefit). */
    @Column(name = "approved_amount", precision = 19, scale = 2)
    private BigDecimal approvedAmount;

    /** VAT the payer approved on the approved amount (adjudications.tax). */
    @Column(name = "approved_tax", precision = 19, scale = 2)
    private BigDecimal approvedTax;

    /** Payer adjudication reasons, "code - description", one per line. */
    @Column(name = "decision_reason", length = 1000)
    private String decisionReason;

    /** Part of the item the payer did not approve, recorded when the claim account is settled. */
    @Column(name = "shortfall_amount", precision = 19, scale = 2)
    private BigDecimal shortfallAmount;

    /** Who carries the shortfall, chosen when the item is settled. */
    @Enumerated(EnumType.STRING)
    @Column(name = "shortfall_responsibility", length = 20)
    private ClaimShortfallResponsibility shortfallResponsibility;

    /** When the item was settled; a settled item is final. */
    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "settled_by", length = 50)
    private String settledBy;
}
