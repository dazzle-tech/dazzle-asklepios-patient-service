package com.dazzle.asklepios.integration.story;

import com.dazzle.asklepios.integration.encounterexport.EncounterExportWriter;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Where the encounter export of a Story is kept, and under which name. The rules are the ones of the existing
 * {@link EncounterExportWriter} (the naming agreed with the partner), so there is one file per encounter however it
 * was saved:
 *
 * <pre>
 * {root}/{ASKPATID}/{ASKPATID}#{APEXPATID}#{EncounterNumber}.json   both systems
 * {root}/{ASKPATID}/{ASKPATID}##{EncounterNumber}.json              ASKLEPIOS only: the APEX part is empty, never filled
 * </pre>
 * The ASKLEPIOS patient id and the encounter are always required; the APEX id is optional, but when the export carries
 * one it must be valid. A file is only replaced by a later delivery of the same encounter under the same name. If the
 * APEX id arrives later, the earlier APEX-less file of that encounter is moved to {@code superseded/} (kept, not deleted)
 * so the visit is not stored twice. A file of the same encounter under a different APEX id is a conflict and is never
 * touched.
 */
final class StoryFiles {

    static final String SUPERSEDED_DIR = "superseded";
    /** Letters, digits, '_' and '-' only: an identifier that can never form a path. */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    /** Folders of the storage root that are not patients. */
    private static final List<String> RESERVED = List.of("story-operations");

    private StoryFiles() {
    }

    /** The parts of one encounter file name. {@code apexPatientId} is null when the patient has no APEX id. */
    record Names(String askPatientId, String apexPatientId, String visit, String fileName) {
    }

    /** The identifiers of an ASKLEPIOS-originated export, validated for what a Story from that source needs. */
    static Names resolve(JsonNode export) {
        String ask = text(export.path("patient").path("askPatientId"));
        if (ask == null) {
            throw invalid("The export has no ASKLEPIOS patient id (patient.askPatientId), which an ASKLEPIOS Story needs.");
        }
        requireValid(ask, "ASKLEPIOS patient id (patient.askPatientId)");

        String apex = text(export.path("patient").path("targetPatientId"));   // optional: the patient may not be in APEX
        if (apex != null) {
            requireValid(apex, "APEX patient id (patient.targetPatientId)");
        }

        Long encounterId = export.path("encounter").path("id").isNumber() ? export.path("encounter").path("id").asLong() : null;
        if (encounterId == null) {
            throw invalid("The export has no encounter id (encounter.id), which a Story always needs.");
        }
        String visit = EncounterExportWriter.visitName(text(export.path("encounter").path("encounterNumber")), encounterId);
        String safeVisit = EncounterExportWriter.safe(visit);
        if (safeVisit.isBlank() || safeVisit.chars().allMatch(c -> c == '_')) {
            throw invalid("The encounter number (encounter.encounterNumber) has no usable characters.");
        }
        return new Names(ask, apex, safeVisit, EncounterExportWriter.fileName(ask, apex, visit));
    }

    /**
     * Saves the export bytes under {@code root/<ASKPATID>/}. Written to a hidden temp file and moved into place in one
     * step, so a reader never sees half a file, then read back and compared. Returns the saved file.
     */
    static Path save(Path rootDir, Names names, byte[] content) throws IOException {
        Path root = rootDir.toAbsolutePath().normalize();
        Path patientDir = root.resolve(names.askPatientId()).normalize();
        Path file = patientDir.resolve(names.fileName()).normalize();
        if (!root.equals(patientDir.getParent()) || !patientDir.equals(file.getParent())) {
            throw new StoryException("storage", HttpStatus.INTERNAL_SERVER_ERROR, "Invalid patient file location.");
        }
        Files.createDirectories(patientDir);

        // the same encounter may already be saved under another APEX part
        List<Path> earlier = new ArrayList<>();
        for (Path other : sameEncounter(patientDir, names)) {
            if (other.equals(file)) {
                continue;
            }
            boolean apexLess = names.apexPatientId() != null && other.getFileName().toString().equals(
                    EncounterExportWriter.fileName(names.askPatientId(), null, names.visit()));
            if (!apexLess) {
                throw new StoryException("storage", HttpStatus.CONFLICT,
                        "This encounter is already saved under a different APEX patient id; nothing was overwritten.");
            }
            earlier.add(other);
        }

        Path tmp = patientDir.resolve("." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(tmp, content, StandardOpenOption.CREATE_NEW);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        if (!Arrays.equals(content, Files.readAllBytes(file))) {
            throw new IOException("saved encounter file does not match");
        }
        for (Path old : earlier) {   // kept, but no longer where a reader looks for the encounter
            Path dir = Files.createDirectories(patientDir.resolve(SUPERSEDED_DIR));
            Path target = dir.resolve(old.getFileName());
            if (Files.exists(target)) {
                target = dir.resolve(old.getFileName() + "." + UUID.randomUUID());
            }
            Files.move(old, target);
        }
        return file;
    }

    /**
     * Writes the encounter as the chart the AI service loads (see {@link StoryChart}): {@code manifest.json} and the
     * encounter's documents in the patient folder. A chart already there that the Story did not write is refused.
     */
    static void saveChart(Path rootDir, Names names, StoryChart.Chart chart, Function<Object, byte[]> json)
            throws IOException {
        Path root = rootDir.toAbsolutePath().normalize();
        Path patientDir = root.resolve(names.askPatientId()).normalize();
        if (!root.equals(patientDir.getParent())) {
            throw new StoryException("storage", HttpStatus.INTERNAL_SERVER_ERROR, "Invalid patient file location.");
        }
        Files.createDirectories(patientDir);
        try {
            StoryChart.write(patientDir, chart, json);
        } catch (StoryChart.Conflict e) {
            throw new StoryException("storage", HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /** Files of the same patient and visit, whatever their APEX part: {ask}#*#{visit}.json. */
    private static List<Path> sameEncounter(Path patientDir, Names names) throws IOException {
        List<Path> found = new ArrayList<>();
        String prefix = names.askPatientId() + "#";
        String suffix = "#" + names.visit() + ".json";
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(patientDir, "*.json")) {
            for (Path p : stream) {
                String n = p.getFileName().toString();
                if (n.startsWith(prefix) && n.endsWith(suffix) && n.length() >= prefix.length() + suffix.length()
                        && n.substring(prefix.length(), n.length() - suffix.length()).indexOf('#') < 0) {
                    found.add(p);
                }
            }
        }
        return found;
    }

    private static void requireValid(String value, String what) {
        if (!IDENTIFIER.matcher(value).matches() || RESERVED.contains(value.toLowerCase())) {
            throw invalid("The " + what + " has characters that are not allowed in a file name, so it was not used.");
        }
    }

    private static StoryException invalid(String message) {
        return new StoryException("validation", HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() || n.asText().isBlank() ? null : n.asText().trim();
    }
}
