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

import java.io.Serializable;
import java.time.Instant;

/**
 * Where one closed visit has been delivered: one row per visit and channel (FOLDER, a partner endpoint later, or
 * PULL:&lt;consumer&gt; when a consumer confirms it pulled the visit). PENDING until delivered; closing the visit again
 * makes every row of the visit PENDING again.
 */
@Entity
@Table(name = "patient_encounter_delivery")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientEncounterDelivery implements Serializable {

    public static final String PENDING = "PENDING";
    public static final String DELIVERED = "DELIVERED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "encounter_id", nullable = false)
    private Long encounterId;

    @Column(name = "channel", nullable = false, length = 50)
    private String channel;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Builder.Default
    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "last_error", length = 500)
    private String lastError;

    /** What the channel answered (a partner response), if anything. */
    @Column(name = "last_response", columnDefinition = "text")
    private String lastResponse;

    /** Where it went: the file path, or the change number a consumer pulled. */
    @Column(name = "location", length = 500)
    private String location;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Builder.Default
    @Column(name = "created_date", nullable = false, updatable = false)
    private Instant createdDate = Instant.now();
}
