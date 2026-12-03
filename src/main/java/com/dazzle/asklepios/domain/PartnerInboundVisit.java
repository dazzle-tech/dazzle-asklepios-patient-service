package com.dazzle.asklepios.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;

/**
 * A visit the partner hospital system sent to Ask, kept as received (one row per partner visit). Sending the same
 * visit again replaces the JSON and counts up {@code version}. Turning it into an Ask visit comes later, once the
 * format is agreed: until then rows stay RECEIVED.
 */
@Entity
@Table(name = "partner_inbound_visit")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PartnerInboundVisit implements Serializable {

    public static final String RECEIVED = "RECEIVED";
    public static final String PROCESSED = "PROCESSED";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The visit id in the partner's system. */
    @Column(name = "partner_encounter_id", nullable = false, unique = true, length = 100)
    private String partnerEncounterId;

    /** The patient id as the partner sent it. */
    @Column(name = "partner_patient_id", length = 100)
    private String partnerPatientId;

    /** The Ask patient, when Ask knows who it is. */
    @Column(name = "patient_id")
    private Long patientId;

    /** The visit JSON as received. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, columnDefinition = "jsonb")
    private String payload;

    /** How many times this visit was received (1 = first time). */
    @Builder.Default
    @Column(name = "version", nullable = false)
    private int version = 1;

    @Builder.Default
    @Column(name = "status", nullable = false, length = 20)
    private String status = RECEIVED;

    @Column(name = "error", length = 500)
    private String error;

    /** The Ask visit made from it, once that is done. */
    @Column(name = "encounter_id")
    private Long encounterId;

    @Builder.Default
    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt = Instant.now();

    @Column(name = "last_received_at")
    private Instant lastReceivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;
}
