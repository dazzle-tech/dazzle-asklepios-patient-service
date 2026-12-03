package com.dazzle.asklepios.integration.encounterexport;

import java.util.Map;

/**
 * One place a closed visit is pushed to (the shared folder now, a partner endpoint later). {@link VisitExportService}
 * keeps one {@code patient_encounter_delivery} row per visit and channel, and retries what failed; a channel only
 * delivers. Adding a destination = one more bean of this type, nothing else changes.
 */
public interface VisitDeliveryChannel {

    /** Stored in patient_encounter_delivery.channel, e.g. FOLDER. At most 50 characters. */
    String name();

    /** Off = its visits are not queued (its configuration is empty). */
    boolean isOn();

    /** true = waits until the partner has accepted the patient (its id is part of what is delivered). */
    boolean needsPartnerPatientId();

    /**
     * Delivers the visit. {@code message} already carries the patient ids (askId_partnerId when known).
     * Throws when it did not work (tried again later).
     */
    Delivered deliver(Map<String, Object> message, Long askPatientId, String partnerPatientId, Long encounterId)
            throws Exception;

    /** Where it went (file path, ...) and what the other side answered, if anything. */
    record Delivered(String location, String response) {}
}
