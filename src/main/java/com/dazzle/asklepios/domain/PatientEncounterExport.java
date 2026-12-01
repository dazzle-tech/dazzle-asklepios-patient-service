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
 * A closed visit whose JSON goes to the patient's folder on the shared server (one row per visit).
 * PENDING until the file is written, then WRITTEN; closing the visit again makes it PENDING again.
 */
@Entity
@Table(name = "patient_encounter_export")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientEncounterExport implements Serializable {

    public static final String PENDING = "PENDING";
    public static final String WRITTEN = "WRITTEN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "encounter_id", nullable = false, unique = true)
    private Long encounterId;

    @Column(name = "patient_id", nullable = false)
    private Long patientId;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    /** The visit JSON, built when the visit was closed. */
    @Column(name = "payload", columnDefinition = "text")
    private String payload;

    @Column(name = "file_path", length = 500)
    private String filePath;

    @Builder.Default
    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "written_at")
    private Instant writtenAt;

    @Builder.Default
    @Column(name = "created_date", nullable = false, updatable = false)
    private Instant createdDate = Instant.now();
}
