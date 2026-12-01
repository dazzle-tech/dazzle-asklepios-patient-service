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

/** A patient whose latest data the partner hospital system has not accepted yet. Removed once it does. */
@Entity
@Table(name = "patient_partner_outbox")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientPartnerOutbox implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "patient_id", nullable = false, unique = true)
    private Long patientId;

    @Builder.Default
    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    /** Facility the user was logged in to at the latest save (from the token). */
    @Column(name = "facility_id")
    private Long facilityId;

    @Column(name = "facility_name", length = 255)
    private String facilityName;

    /** The last message sent (JSON), to check a send without the logs. */
    @Column(name = "last_payload", columnDefinition = "text")
    private String lastPayload;

    /** The partner's full answer to it (or the error when there was no answer). */
    @Column(name = "last_response", columnDefinition = "text")
    private String lastResponse;

    @Builder.Default
    @Column(name = "created_date", nullable = false, updatable = false)
    private Instant createdDate = Instant.now();
}
