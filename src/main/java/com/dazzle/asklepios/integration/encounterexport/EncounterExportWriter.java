package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.domain.PatientEncounterExport;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.dazzle.asklepios.repository.PatientEncounterExportRepository;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes the JSON of each closed visit to the patient's folder on the shared server:
 * {@code <visit-folder>/<askPatientId>/<askPatientId>#<partnerPatientId>#<encounterNumber>.json}
 * (the naming agreed with the partner: one folder per Ask patient, one file per visit).
 * <p>
 * The JSON is built right after the visit is closed (with the user's token, so names from setup are filled) and
 * kept in {@code patient_encounter_export}; the file is written in the background. A visit whose patient the
 * partner has not accepted yet waits (no partner id = no folder name), as does one whose write failed; both are
 * tried again every {@code visit-retry-ms}. Closing the visit again (an amendment) rebuilds it and rewrites the file.
 * Off while {@code PARTNER_VISIT_FOLDER} is empty.
 */
@Service
public class EncounterExportWriter {

    private static final Logger LOG = LoggerFactory.getLogger(EncounterExportWriter.class);
    static final String WAITING_FOR_PARTNER_ID = "waiting for the partner patient id";

    private final PartnerProperties properties;
    private final EncounterExportBuilder builder;
    private final PatientEncounterExportRepository exports;
    private final PatientPartnerLinkRepository links;
    private final PatientEncounterRepository encounters;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate newTransaction;
    private final TaskExecutor executor;
    private final Object lock = new Object();

    public EncounterExportWriter(PartnerProperties properties, EncounterExportBuilder builder,
                                 PatientEncounterExportRepository exports, PatientPartnerLinkRepository links,
                                 PatientEncounterRepository encounters, ObjectMapper objectMapper,
                                 PlatformTransactionManager transactionManager,
                                 @Qualifier("applicationTaskExecutor") ObjectProvider<TaskExecutor> executor) {
        this.properties = properties;
        this.builder = builder;
        this.exports = exports;
        this.links = links;
        this.encounters = encounters;
        this.objectMapper = objectMapper;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.executor = executor.getIfAvailable(() -> new SimpleAsyncTaskExecutor("visit-export-"));
    }

    /** A visit was completed, discharged or its amendment finished. Never throws into the caller. */
    public void visitClosed(Long encounterId) {
        if (!properties.isVisitExportOn() || encounterId == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    record(encounterId);
                }
            });
        } else {
            record(encounterId);
        }
    }

    /** Builds the JSON now (the user's request) and keeps it; the file is written in the background. */
    void record(Long encounterId) {
        try {
            String payload = null;
            Long patientId = null;
            try {
                Map<String, Object> message = newTransaction.execute(s -> builder.build(encounterId));
                payload = objectMapper.writeValueAsString(message);
                patientId = askPatientId(message);
            } catch (Exception e) {
                LOG.warn("[VISIT-EXPORT] encounterId={} JSON not built now, will be built when written: {}",
                        encounterId, e.getMessage());
            }
            if (patientId == null) {
                patientId = newTransaction.execute(s -> encounters.findById(encounterId)
                        .map(e -> e.getPatient() == null ? null : e.getPatient().getId()).orElse(null));
            }
            if (patientId == null) {
                LOG.warn("[VISIT-EXPORT] encounterId={} has no patient; nothing to write", encounterId);
                return;
            }
            Long patient = patientId;
            String json = payload;
            newTransaction.executeWithoutResult(s -> {
                PatientEncounterExport row = exports.findByEncounterId(encounterId)
                        .orElseGet(() -> PatientEncounterExport.builder().encounterId(encounterId).build());
                row.setPatientId(patient);
                row.setStatus(PatientEncounterExport.PENDING);
                row.setPayload(json);
                row.setAttempts(0);
                row.setLastError(null);
                row.setClosedAt(Instant.now());
                exports.save(row);
            });
            executor.execute(() -> write(encounterId));
        } catch (Exception e) {
            LOG.warn("[VISIT-EXPORT] encounterId={} could not be recorded: {}", encounterId, e.getMessage());
        }
    }

    /** Visits still waiting for their file. */
    @Scheduled(initialDelayString = "${application.integration.partner.visit-retry-ms:300000}",
            fixedDelayString = "${application.integration.partner.visit-retry-ms:300000}")
    public void writePending() {
        if (!properties.isVisitExportOn()) {
            return;
        }
        try {
            exports.findPendingEncounterIds().forEach(this::write);
        } catch (Exception e) {
            LOG.warn("[VISIT-EXPORT] could not read the visits waiting for their file: {}", e.getMessage());
        }
    }

    /** Writes the visit's file if its patient has a partner id. Never throws. */
    void write(Long encounterId) {
        synchronized (lock) {
            PatientEncounterExport row = exports.findByEncounterId(encounterId).orElse(null);
            if (row == null || !PatientEncounterExport.PENDING.equals(row.getStatus())) {
                return;
            }
            try {
                String partnerId = links.findByPatientId(row.getPatientId())
                        .map(PatientPartnerLink::getPartnerPatientId).filter(id -> !id.isBlank()).orElse(null);
                if (partnerId == null) {
                    // not a failure: the folder name needs the partner id; tried again later
                    row.setLastError(WAITING_FOR_PARTNER_ID);
                    row.setLastAttemptAt(Instant.now());
                    exports.save(row);
                    return;
                }
                String payload = row.getPayload() != null ? row.getPayload()
                        : objectMapper.writeValueAsString(newTransaction.execute(s -> builder.build(encounterId)));
                Map<String, Object> message = objectMapper.readValue(payload, new TypeReference<LinkedHashMap<String, Object>>() {});
                String askId = String.valueOf(row.getPatientId());
                setPatientIds(message, row.getPatientId(), partnerId);

                Path dir = Path.of(properties.getVisitFolder()).resolve(safe(askId));
                Path file = dir.resolve(fileName(askId, partnerId, visitName(message, encounterId)));
                String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(message);
                writeAtomically(dir, file, json);

                row.setPayload(objectMapper.writeValueAsString(message));
                row.setStatus(PatientEncounterExport.WRITTEN);
                row.setFilePath(file.toString());
                row.setWrittenAt(Instant.now());
                row.setLastError(null);
                row.setLastAttemptAt(Instant.now());
                exports.save(row);
                LOG.info("[VISIT-EXPORT] encounterId={} written to {}", encounterId, file);
            } catch (Exception e) {
                String error = e.getClass().getSimpleName() + ": " + e.getMessage();
                LOG.warn("[VISIT-EXPORT] encounterId={} not written: {}", encounterId, error);
                try {
                    row.setAttempts(row.getAttempts() + 1);
                    row.setLastError(error.length() > 500 ? error.substring(0, 500) : error);
                    row.setLastAttemptAt(Instant.now());
                    exports.save(row);
                } catch (Exception ignored) {
                    // the next run tries again
                }
            }
        }
    }

    /** Written to a hidden temp file first, then moved: a reader never sees half a file. */
    private static void writeAtomically(Path dir, Path file, String json) throws java.io.IOException {
        Files.createDirectories(dir);
        Path tmp = dir.resolve("." + file.getFileName() + ".tmp");
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @SuppressWarnings("unchecked")
    private static void setPatientIds(Map<String, Object> message, Long askId, String partnerId) {
        if (message.get("patient") instanceof Map<?, ?> p) {
            Map<String, Object> patient = (Map<String, Object>) p;
            patient.put("id", askId + "_" + partnerId);
            patient.put("targetPatientId", partnerId);
        }
    }

    private static Long askPatientId(Map<String, Object> message) {
        return message.get("patient") instanceof Map<?, ?> p && p.get("askPatientId") instanceof Number n
                ? n.longValue() : null;
    }

    private static String visitName(Map<String, Object> message, Long encounterId) {
        return visitName(message.get("encounter") instanceof Map<?, ?> e && e.get("encounterNumber") instanceof String n
                ? n : null, encounterId);
    }

    /** The visit part of a file name: the encounter number, or the encounter id when it has no number. */
    public static String visitName(String encounterNumber, Long encounterId) {
        return encounterNumber != null && !encounterNumber.isBlank() ? encounterNumber : String.valueOf(encounterId);
    }

    /**
     * {@code <askPatientId>#<partnerPatientId>#<encounterNumber>.json}, each part made safe. A visit of a patient the
     * partner has not registered has no partner id: that part is left empty ({@code <askPatientId>##<visit>.json}),
     * never filled with another id. This is the one naming rule for every writer of encounter files.
     */
    public static String fileName(String askId, String partnerId, String visit) {
        return safe(askId) + "#" + (partnerId == null || partnerId.isBlank() ? "" : safe(partnerId)) + "#" + safe(visit)
                + ".json";
    }

    /** Keeps letters, digits, '-' and '_' only, so a value can never leave the folder. */
    public static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
