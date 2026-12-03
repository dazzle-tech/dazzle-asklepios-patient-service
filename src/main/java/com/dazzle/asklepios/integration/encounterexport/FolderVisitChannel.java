package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * Writes each closed visit to the patient's folder on the shared server:
 * {@code <visit-folder>/<askPatientId>/<askPatientId>#<partnerPatientId>#<encounterNumber>.json}
 * (the naming agreed with the partner: one folder per Ask patient, one file per visit). Off while
 * {@code PARTNER_VISIT_FOLDER} is empty.
 */
@Component
public class FolderVisitChannel implements VisitDeliveryChannel {

    public static final String NAME = "FOLDER";

    private final PartnerProperties properties;
    private final ObjectMapper objectMapper;

    public FolderVisitChannel(PartnerProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isOn() {
        return properties.isVisitFolderOn();
    }

    @Override
    public boolean needsPartnerPatientId() {
        return true;   // part of the file name
    }

    @Override
    public Delivered deliver(Map<String, Object> message, Long askPatientId, String partnerPatientId, Long encounterId)
            throws IOException {
        String askId = String.valueOf(askPatientId);
        Path dir = Path.of(properties.getVisitFolder()).resolve(safe(askId));
        Path file = dir.resolve(fileName(askId, partnerPatientId, visitName(message, encounterId)));
        writeAtomically(dir, file, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(message));
        return new Delivered(file.toString(), null);
    }

    /** Written to a hidden temp file first, then moved: a reader never sees half a file. */
    private static void writeAtomically(Path dir, Path file, String json) throws IOException {
        Files.createDirectories(dir);
        Path tmp = dir.resolve("." + file.getFileName() + ".tmp");
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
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
