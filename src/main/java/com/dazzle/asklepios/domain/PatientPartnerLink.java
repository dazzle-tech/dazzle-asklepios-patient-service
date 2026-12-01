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

/** The same patient in the partner hospital system: its id there, returned when the patient was registered. */
@Entity
@Table(name = "patient_partner_link")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientPartnerLink implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "patient_id", nullable = false, unique = true)
    private Long patientId;

    @Column(name = "partner_patient_id", nullable = false, length = 50)
    private String partnerPatientId;

    @Column(name = "registration_number", length = 50)
    private String registrationNumber;

    @Column(name = "last_message_id", length = 50)
    private String lastMessageId;

    @Builder.Default
    @Column(name = "created_date", nullable = false, updatable = false)
    private Instant createdDate = Instant.now();

    @Column(name = "last_sent_at")
    private Instant lastSentAt;

    /** The last message sent (JSON), to check a send without the logs. */
    @Column(name = "last_payload", columnDefinition = "text")
    private String lastPayload;

    /** The partner's full answer to it (or the error when there was no answer). */
    @Column(name = "last_response", columnDefinition = "text")
    private String lastResponse;
}
