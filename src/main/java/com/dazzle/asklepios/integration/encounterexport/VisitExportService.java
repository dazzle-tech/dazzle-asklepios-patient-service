package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.domain.PatientEncounterDelivery;
import com.dazzle.asklepios.domain.PatientEncounterExport;
import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.dazzle.asklepios.repository.PatientEncounterDeliveryRepository;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Closed visits: builds the JSON once and keeps it, then delivers it to every channel that is on.
 * <ol>
 *   <li>Right after a visit is closed (completed, discharged, amendment finished) the JSON is built with the user's
 *       token (names from setup are filled) and kept in {@code patient_encounter_export} with a new change number.</li>
 *   <li>Each channel that is on ({@link VisitDeliveryChannel}: the shared folder now) gets a PENDING row in
 *       {@code patient_encounter_delivery} and delivers in the background. A channel that needs the partner's patient
 *       id waits for it; a failed delivery is tried again every {@code visit-retry-ms}. Channels never wait on each
 *       other.</li>
 *   <li>Consumers that pull (the partner's job) read the kept visits through {@code /api/patient/partner/visits}
 *       and may confirm what they took ({@link #acknowledge}).</li>
 * </ol>
 * Nothing is kept while {@code PARTNER_VISIT_RECORD} is false and no channel is on.
 */
@Service
public class VisitExportService {

    private static final Logger LOG = LoggerFactory.getLogger(VisitExportService.class);
    static final String WAITING_FOR_PARTNER_ID = "waiting for the partner patient id";
    public static final String PULL_PREFIX = "PULL:";
    /** After this many failed tries a visit is left (with its last error) until it is closed again. */
    static final int MAX_ATTEMPTS = 10;

    private final PartnerProperties properties;
    private final EncounterExportBuilder builder;
    private final PatientEncounterExportRepository exports;
    private final PatientEncounterDeliveryRepository deliveries;
    private final PatientPartnerLinkRepository links;
    private final PatientEncounterRepository encounters;
    private final List<VisitDeliveryChannel> channels;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate newTransaction;
    private final TaskExecutor executor;
    private final Object lock = new Object();

    public VisitExportService(PartnerProperties properties, EncounterExportBuilder builder,
                              PatientEncounterExportRepository exports, PatientEncounterDeliveryRepository deliveries,
                              PatientPartnerLinkRepository links, PatientEncounterRepository encounters,
                              List<VisitDeliveryChannel> channels, ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager,
                              @Qualifier("applicationTaskExecutor") ObjectProvider<TaskExecutor> executor) {
        this.properties = properties;
        this.builder = builder;
        this.exports = exports;
        this.deliveries = deliveries;
        this.links = links;
        this.encounters = encounters;
        this.channels = List.copyOf(channels);
        this.objectMapper = objectMapper;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.executor = executor.getIfAvailable(() -> new SimpleAsyncTaskExecutor("visit-export-"));
    }

    // ---- 1. a visit is closed ----------------------------------------------------------------------

    /** A visit was completed, discharged or its amendment finished. Never throws into the caller. */
    public void visitClosed(Long encounterId) {
        if (!properties.isVisitRecordOn() || encounterId == null) {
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

    /** Builds the JSON now (the user's request), keeps it and queues it for every channel that is on. */
    void record(Long encounterId) {
        try {
            if (fromPartner(encounterId)) {
                return;   // the partner's own visit: never sent back to it
            }
            String payload = null;
            Long patientId = null;
            try {
                Map<String, Object> message = newTransaction.execute(s -> builder.build(encounterId));
                payload = objectMapper.writeValueAsString(message);
                patientId = askPatientId(message);
            } catch (Exception e) {
                LOG.warn("[VISIT-EXPORT] encounterId={} JSON not built now, will be built when delivered: {}",
                        encounterId, e.getMessage());
            }
            if (patientId == null) {
                patientId = newTransaction.execute(s -> encounters.findById(encounterId)
                        .map(e -> e.getPatient() == null ? null : e.getPatient().getId()).orElse(null));
            }
            if (patientId == null) {
                LOG.warn("[VISIT-EXPORT] encounterId={} has no patient; nothing kept", encounterId);
                return;
            }
            Long patient = patientId;
            String json = payload;
            List<VisitDeliveryChannel> on = channels.stream().filter(VisitDeliveryChannel::isOn).toList();
            newTransaction.executeWithoutResult(s -> {
                PatientEncounterExport row = exports.findByEncounterId(encounterId)
                        .orElseGet(() -> PatientEncounterExport.builder().encounterId(encounterId).build());
                row.setPatientId(patient);
                row.setPayload(json);
                row.setClosedAt(Instant.now());
                row.setChangeSeq(exports.nextChangeSeq());
                exports.save(row);
                // closed again: every channel and consumer gets the new version
                deliveries.findByEncounterId(encounterId).forEach(d -> {
                    reset(d);
                    deliveries.save(d);
                });
                for (VisitDeliveryChannel channel : on) {
                    if (deliveries.findByEncounterIdAndChannel(encounterId, channel.name()).isEmpty()) {
                        deliveries.save(PatientEncounterDelivery.builder().encounterId(encounterId)
                                .channel(channel.name()).status(PatientEncounterDelivery.PENDING).build());
                    }
                }
            });
            on.forEach(channel -> executor.execute(() -> deliver(encounterId, channel)));
        } catch (Exception e) {
            LOG.warn("[VISIT-EXPORT] encounterId={} could not be kept: {}", encounterId, e.getMessage());
        }
    }

    /** A visit received from the partner (source = PARTNER). */
    private boolean fromPartner(Long encounterId) {
        String source = newTransaction.execute(s -> encounters.findById(encounterId)
                .map(com.dazzle.asklepios.domain.PatientEncounter::getSource).orElse(null));
        return com.dazzle.asklepios.integration.partner.PartnerVisitImporter.SOURCE.equals(source);
    }

    private static void reset(PatientEncounterDelivery d) {
        d.setStatus(PatientEncounterDelivery.PENDING);
        d.setAttempts(0);
        d.setLastError(null);
        d.setDeliveredAt(null);
    }

    // ---- 2. push channels --------------------------------------------------------------------------

    /** Visits a channel has not delivered yet. */
    @Scheduled(initialDelayString = "${application.integration.partner.visit-retry-ms:300000}",
            fixedDelayString = "${application.integration.partner.visit-retry-ms:300000}")
    public void deliverPending() {
        for (VisitDeliveryChannel channel : channels) {
            if (!channel.isOn()) {
                continue;
            }
            try {
                deliveries.findPendingEncounterIds(channel.name(), MAX_ATTEMPTS).forEach(id -> deliver(id, channel));
            } catch (Exception e) {
                LOG.warn("[VISIT-EXPORT] could not read the visits waiting for {}: {}", channel.name(), e.getMessage());
            }
        }
    }

    /** Delivers one visit to one channel. Never throws. */
    void deliver(Long encounterId, VisitDeliveryChannel channel) {
        synchronized (lock) {
            PatientEncounterDelivery row = deliveries.findByEncounterIdAndChannel(encounterId, channel.name()).orElse(null);
            PatientEncounterExport visit = exports.findByEncounterId(encounterId).orElse(null);
            if (row == null || visit == null || !PatientEncounterDelivery.PENDING.equals(row.getStatus())) {
                return;
            }
            try {
                String partnerId = partnerPatientId(visit.getPatientId());
                if (partnerId == null && channel.needsPartnerPatientId()) {
                    // not a failure: tried again on the next run
                    row.setLastError(WAITING_FOR_PARTNER_ID);
                    row.setLastAttemptAt(Instant.now());
                    deliveries.save(row);
                    return;
                }
                Map<String, Object> message = message(visit, partnerId);
                VisitDeliveryChannel.Delivered done =
                        channel.deliver(message, visit.getPatientId(), partnerId, encounterId);
                row.setStatus(PatientEncounterDelivery.DELIVERED);
                row.setLocation(done == null ? null : cut(done.location()));
                row.setLastResponse(done == null ? null : done.response());
                row.setDeliveredAt(Instant.now());
                row.setLastError(null);
                row.setLastAttemptAt(Instant.now());
                deliveries.save(row);
                LOG.info("[VISIT-EXPORT] encounterId={} delivered to {} ({})", encounterId, channel.name(),
                        row.getLocation());
            } catch (Exception e) {
                String error = describe(e);
                LOG.warn("[VISIT-EXPORT] encounterId={} not delivered to {}: {}", encounterId, channel.name(), error);
                try {
                    row.setAttempts(row.getAttempts() + 1);
                    row.setLastError(cut(error));
                    row.setLastAttemptAt(Instant.now());
                    deliveries.save(row);
                } catch (Exception ignored) {
                    // the next run tries again
                }
            }
        }
    }

    // ---- 3. pull consumers -------------------------------------------------------------------------

    /** Kept visits closed or changed after {@code afterSeq}, oldest first (at most 200). */
    public List<PulledVisit> visitsAfter(long afterSeq, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return exports.findByChangeSeqGreaterThanOrderByChangeSeqAsc(afterSeq, PageRequest.of(0, size))
                .stream().map(this::pulled).toList();
    }

    public Optional<PulledVisit> visit(Long encounterId) {
        return exports.findByEncounterId(encounterId).map(this::pulled);
    }

    /**
     * A consumer confirms it took the visit as of change {@code changeSeq} (the current one when null).
     * Confirming an older change leaves it PENDING: the visit changed again after it was taken.
     * Returns false when there is no such visit.
     */
    public boolean acknowledge(Long encounterId, String consumer, Long changeSeq) {
        PatientEncounterExport visit = exports.findByEncounterId(encounterId).orElse(null);
        if (visit == null) {
            return false;
        }
        String channel = PULL_PREFIX + consumerName(consumer);
        PatientEncounterDelivery row = deliveries.findByEncounterIdAndChannel(encounterId, channel)
                .orElseGet(() -> PatientEncounterDelivery.builder().encounterId(encounterId).channel(channel).build());
        long taken = changeSeq == null ? visit.getChangeSeq() : changeSeq;
        boolean current = taken >= visit.getChangeSeq();
        row.setStatus(current ? PatientEncounterDelivery.DELIVERED : PatientEncounterDelivery.PENDING);
        row.setLocation("changeSeq " + taken);
        row.setDeliveredAt(current ? Instant.now() : null);
        row.setLastAttemptAt(Instant.now());
        row.setLastError(current ? null : "confirmed an older version (changeSeq " + taken + " < " + visit.getChangeSeq() + ")");
        deliveries.save(row);
        return true;
    }

    /** Letters, digits, '-' and '_' only, at most 40: the consumer's part of the channel name. */
    static String consumerName(String consumer) {
        String name = consumer == null || consumer.isBlank() ? "default" : consumer.trim().replaceAll("[^A-Za-z0-9_-]", "_");
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    private PulledVisit pulled(PatientEncounterExport visit) {
        String partnerId = partnerPatientId(visit.getPatientId());
        Map<String, Object> message;
        try {
            message = message(visit, partnerId);
        } catch (Exception e) {
            message = Map.of("error", "not built: " + e.getMessage());
        }
        return new PulledVisit(visit.getChangeSeq(), visit.getEncounterId(), visit.getPatientId(), partnerId,
                visit.getClosedAt(), message);
    }

    /** One visit as a pulling consumer receives it; {@code message} is the same JSON the channels deliver. */
    public record PulledVisit(Long changeSeq, Long encounterId, Long askPatientId, String partnerPatientId,
                              Instant closedAt, Map<String, Object> message) {}

    // ---- helpers -----------------------------------------------------------------------------------

    /** The kept JSON (built now if it could not be built at closing), with the partner id when there is one. */
    private Map<String, Object> message(PatientEncounterExport visit, String partnerId) throws Exception {
        String payload = visit.getPayload();
        if (payload == null) {
            payload = objectMapper.writeValueAsString(newTransaction.execute(s -> builder.build(visit.getEncounterId())));
            visit.setPayload(payload);
            exports.save(visit);
        }
        Map<String, Object> message = objectMapper.readValue(payload, new TypeReference<LinkedHashMap<String, Object>>() {});
        if (partnerId != null) {
            setPatientIds(message, visit.getPatientId(), partnerId);
        }
        return message;
    }

    private String partnerPatientId(Long patientId) {
        return links.findByPatientId(patientId)
                .map(PatientPartnerLink::getPartnerPatientId).filter(id -> !id.isBlank()).orElse(null);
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

    /** The error and, when it wraps another, its root cause: the part that says what actually happened. */
    public static String describe(Throwable e) {
        String text = e.getClass().getSimpleName() + ": " + e.getMessage();
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root == e ? text : text + " <- " + root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private static String cut(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
    }
}
