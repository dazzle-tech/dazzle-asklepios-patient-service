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
 * The JSON of a closed visit, kept so it can be delivered (one row per visit). Closing the visit again (an amendment)
 * rebuilds it and gives it a new {@code changeSeq}, so the partner's pull sees it again. Where each visit has been
 * delivered is in {@link PatientEncounterDelivery}.
 */
@Entity
@Table(name = "patient_encounter_export")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientEncounterExport implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "encounter_id", nullable = false, unique = true)
    private Long encounterId;

    @Column(name = "patient_id", nullable = false)
    private Long patientId;

    /** The visit JSON, built when the visit was closed. */
    @Column(name = "payload", columnDefinition = "text")
    private String payload;

    /** Grows every time a visit is (re)closed: the cursor of the pull API. */
    @Column(name = "change_seq", nullable = false)
    private Long changeSeq;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Builder.Default
    @Column(name = "created_date", nullable = false, updatable = false)
    private Instant createdDate = Instant.now();
}
