package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimStatus;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.ClaimWaseelResponseSource;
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

/**
 * Append-only history of the Waseel responses that changed a claim's decision, kept as received,
 * with the statuses and approved amount read from each one.
 */
@Entity
@Table(name = "claim_waseel_response_log")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClaimWaseelResponseLog extends AbstractAuditingEntity<Long> implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_request_id", nullable = false)
    private Long claimRequestId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 30)
    private ClaimWaseelResponseSource source;

    @Enumerated(EnumType.STRING)
    @Column(name = "waseel_status", length = 50)
    private WaseelClaimStatus waseelStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_status", length = 50)
    private ClaimStatus claimStatus;

    @Column(name = "approved_amount", precision = 19, scale = 2)
    private BigDecimal approvedAmount;

    @Column(name = "response_json", columnDefinition = "TEXT")
    private String responseJson;
}
