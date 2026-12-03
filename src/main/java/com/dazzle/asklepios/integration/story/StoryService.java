package com.dazzle.asklepios.integration.story;

import com.dazzle.asklepios.domain.PatientEncounter;
import com.dazzle.asklepios.integration.encounterexport.EncounterExportBuilder;
import com.dazzle.asklepios.repository.PatientEncounterRepository;
import com.dazzle.asklepios.security.SecurityUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * The Story workflow for one visit: the existing encounter export is built (same {@link EncounterExportBuilder} as
 * GET /api/patient/encounter/{id}/export) and saved unchanged in the shared patient storage and also written as the chart folder PatientStoryAgent's existing
 * load endpoint reads from disk (see {@link StoryChart}; the export is not sent over HTTP), and its validated answer is
 * saved in a Story operation folder. Nothing here logs patient data; only ids and stages are logged.
 *
 * <pre>
 * {root}/{ASKPATID}/{ASKPATID}#{APEXPATID}#{EncounterID}.json      the encounter export; one file per encounter
 * {root}/{ASKPATID}/manifest.json                                  the chart the AI service loads (the visit delivered last)
 * {root}/{ASKPATID}/encounters/{EncounterID}/*.json                the chart documents and manifest of each visit
 * {root}/story-operations/{operationId}/prepared-story.json        the AI service's answer, byte for byte
 * {root}/story-operations/{operationId}/operation.json             who, which visit, status (COMPLETE only after the answer is saved)
 * </pre>
 * An encounter file is replaced only by a later delivery of the same encounter (atomically, so a reader sees the old or the
 * new file, never half of one); another encounter's file is never touched. The operation id is the opaque artifact id given
 * to the browser; operation files are only ever created.
 */
@Service
public class StoryService {

    private static final Logger LOG = LoggerFactory.getLogger(StoryService.class);
    private static final Pattern ARTIFACT_ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    /** The Story operation folder lives in the same root, so it can never be a patient folder. */
    private static final String OPERATIONS_DIR = "story-operations";
    static final String PREPARED_FILE = "prepared-story.json";
    static final String OPERATION_FILE = "operation.json";
    static final String COMPLETE = "COMPLETE";

    private final EncounterExportBuilder builder;
    private final PatientEncounterRepository encounters;
    private final StoryProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient.Builder restClientBuilder;
    private volatile RestClient aiClient;
    /** One Story at a time per patient: the chart the AI service loads is the patient's {@code manifest.json}. */
    private final ConcurrentMap<String, Object> patientLocks = new ConcurrentHashMap<>();

    public StoryService(EncounterExportBuilder builder, PatientEncounterRepository encounters,
                        StoryProperties properties, ObjectMapper objectMapper, RestClient.Builder restClientBuilder) {
        this.builder = builder;
        this.encounters = encounters;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClientBuilder = restClientBuilder;
    }

    /** Result for the browser: an opaque id and the ids it already knows. No path, no clinical data. */
    public record Started(String artifactId, Long encounterId, Long patientId, String askPatientId,
                          String apexPatientId) {
    }

    public Started run(Long encounterId) {
        PatientEncounter encounter = authorize(encounterId);
        Long patientId = encounter.getPatient() == null ? null : encounter.getPatient().getId();

        // 1. export: the existing builder
        byte[] source;
        JsonNode export;
        try {
            Map<String, Object> message = builder.build(encounterId);
            source = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(message)
                    .getBytes(StandardCharsets.UTF_8);
            export = objectMapper.readTree(source);
        } catch (StoryException e) {
            throw e;
        } catch (Exception e) {
            LOG.warn("[STORY] encounterId={} export failed: {}", encounterId, e.getClass().getSimpleName());
            throw new StoryException("export", HttpStatus.BAD_GATEWAY, "The encounter export could not be built.");
        }
        // 2. validate the export before anything is saved
        String exportPatient = text(export.path("patient").path("id"));
        if (!"ENCOUNTER_CLOSED".equals(text(export.path("messageType"))) || exportPatient == null
                || export.path("encounter").path("id").asLong(-1) != encounterId
                || export.path("patient").path("askPatientId").asLong(-1) != (patientId == null ? -2 : patientId)) {
            throw new StoryException("validation", HttpStatus.UNPROCESSABLE_ENTITY,
                    "The export does not match the selected patient and encounter.");
        }

        // 3. the identifiers of the file name, from the export itself: ASKLEPIOS patient and encounter are required,
        //    the APEX patient id is optional (a patient not registered in APEX has none) and is never made up
        StoryFiles.Names names = StoryFiles.resolve(export);

        // one Story at a time per patient: save, AI call and answer all use the same patient manifest
        synchronized (patientLocks.computeIfAbsent(names.askPatientId(), k -> new Object())) {
            // 4. storage: save the export unchanged as {ASKPATID}/{ASKPATID}#{APEXPATID}#{EncounterNumber}.json (APEX part
            //    empty when there is none), then check it
            String encounterFile = names.fileName();
            UUID operationId = UUID.randomUUID();
            Path dir = operationDir(operationId.toString());
            try {
                Path root = Paths.get(properties.getFilesDir());
                StoryFiles.save(root, names, source);
                StoryFiles.saveChart(root, names, StoryChart.build(
                        objectMapper.convertValue(export, new TypeReference<Map<String, Object>>() { }),
                        names.askPatientId(), names.visit()), this::toJson);
                Files.createDirectories(dir.getParent());
                Files.createDirectory(dir);   // fails if it exists: nothing is ever reused or overwritten
            } catch (StoryException e) {
                throw e;
            } catch (Exception e) {
                LOG.error("[STORY] encounterId={} storage not usable: {}", encounterId, e.getClass().getSimpleName());
                throw new StoryException("storage", HttpStatus.INTERNAL_SERVER_ERROR,
                        "The patient storage folder is not writable by the service. Check PATIENTS_FILES_ROOT.");
            }

            try {
                // 5. AI service: reads that saved file from the shared storage
                String answer = callAi(names);
                // 6. validate the answer
                JsonNode prepared = validatePrepared(answer, exportPatient);
                // 7. save the answer, then the operation record (COMPLETE only now)
                writeNew(dir.resolve(PREPARED_FILE), answer.getBytes(StandardCharsets.UTF_8));
                writeOperation(dir, operationId.toString(), encounterId, patientId, COMPLETE, null, encounterFile);
                LOG.info("[STORY] encounterId={} operation={} complete", encounterId, operationId);
                return new Started(operationId.toString(), encounterId, patientId, names.askPatientId(), names.apexPatientId());
            } catch (StoryException e) {
                markFailed(dir, operationId.toString(), encounterId, patientId, e.getStage(), encounterFile);
                throw e;
            } catch (Exception e) {
                markFailed(dir, operationId.toString(), encounterId, patientId, "storage", encounterFile);
                LOG.error("[STORY] encounterId={} operation={} save failed: {}", encounterId, operationId,
                        e.getClass().getSimpleName());
                throw new StoryException("storage", HttpStatus.INTERNAL_SERVER_ERROR,
                        "The prepared story could not be saved.");
            }
        }
    }

    /** The prepared JSON of a completed operation, for a user who may see its visit. */
    public String read(String artifactId) {
        if (artifactId == null || !ARTIFACT_ID.matcher(artifactId).matches()) {
            throw new StoryException("retrieval", HttpStatus.NOT_FOUND, "Story not found.");
        }
        Path dir = operationDir(artifactId);
        try {
            JsonNode op = objectMapper.readTree(Files.readAllBytes(dir.resolve(OPERATION_FILE)));
            if (!COMPLETE.equals(text(op.path("status")))) {
                throw new StoryException("retrieval", HttpStatus.NOT_FOUND, "Story not found.");
            }
            authorize(op.path("encounterId").asLong(-1));
            Long facility = SecurityUtils.getCurrentUserFacility().orElse(null);
            if (facility == null || op.path("facilityId").asLong(-1) != facility) {
                throw new StoryException("authorization", HttpStatus.FORBIDDEN, "You cannot open this Story.");
            }
            return Files.readString(dir.resolve(PREPARED_FILE), StandardCharsets.UTF_8);
        } catch (StoryException e) {
            throw e;
        } catch (java.nio.file.NoSuchFileException e) {
            throw new StoryException("retrieval", HttpStatus.NOT_FOUND, "Story not found.");
        } catch (IOException e) {
            LOG.error("[STORY] operation={} could not be read: {}", artifactId, e.getClass().getSimpleName());
            throw new StoryException("retrieval", HttpStatus.INTERNAL_SERVER_ERROR, "The Story could not be read.");
        }
    }

    // ---- access ----------------------------------------------------------------------------------------

    /**
     * The visit must exist and belong to the facility the user is logged in to; patient-portal users never.
     * (ASKLEPIOS has no finer patient-level rule than the facility; this is the same boundary the user works within.)
     */
    private PatientEncounter authorize(Long encounterId) {
        if (encounterId == null || SecurityUtils.isPatientPortalUser()) {
            throw new StoryException("authorization", HttpStatus.FORBIDDEN, "You cannot open this Story.");
        }
        PatientEncounter encounter = encounters.findById(encounterId).orElseThrow(
                () -> new StoryException("authorization", HttpStatus.NOT_FOUND, "Encounter not found."));
        Long facility = SecurityUtils.getCurrentUserFacility().orElse(null);
        if (facility == null || !facility.equals(encounter.getFacilityId())) {
            throw new StoryException("authorization", HttpStatus.FORBIDDEN, "You cannot open this Story.");
        }
        return encounter;
    }

    // ---- AI service ------------------------------------------------------------------------------------

    private String callAi(StoryFiles.Names names) {
        try {
            String body = client().post()
                    .uri(u -> {
                        u.path(properties.getAiLoadPath()).queryParam("encounter_id", names.visit());
                        if (names.apexPatientId() != null) {   // only a real APEX id is ever sent
                            u.queryParam("apex_patient_id", names.apexPatientId());
                        }
                        return u.build(names.askPatientId());
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String.class);
            if (body == null || body.isBlank()) {
                throw new StoryException("ai-service", HttpStatus.BAD_GATEWAY, "The AI service returned nothing.");
            }
            return body;
        } catch (ResourceAccessException e) {
            throw new StoryException("ai-service", HttpStatus.SERVICE_UNAVAILABLE, "The AI service is not available.");
        } catch (RestClientResponseException e) {
            String why = e.getStatusCode().value() == 422 ? intakeReason(e.getResponseBodyAsString())
                    : e.getStatusCode().value() == 404 ? notFoundReason(e.getResponseBodyAsString())
                    : null;
            throw new StoryException("ai-service", HttpStatus.BAD_GATEWAY,
                    why != null ? "The AI service could not use the export: " + why
                            : "The AI service failed (HTTP " + e.getStatusCode().value() + ").");
        }
    }

    private byte[] toJson(Object value) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
        } catch (Exception e) {
            throw new IllegalStateException("chart document is not JSON", e);
        }
    }

    /** The AI service's own words for a 404 ({detail: "..."}), without the server path it may contain. */
    private String notFoundReason(String body) {
        try {
            String detail = text(objectMapper.readTree(body).path("detail"));
            if (detail == null) {
                return null;
            }
            int path = detail.indexOf(" under ");
            detail = path > 0 ? detail.substring(0, path) : detail;
            return "the AI service reported: " + detail.substring(0, Math.min(200, detail.length()));
        } catch (Exception e) {
            return null;
        }
    }

    /** The loader refuses with {detail:{stage, field, message}}: names a source field, never a value. */
    private String intakeReason(String body) {
        try {
            String message = text(objectMapper.readTree(body).path("detail").path("message"));
            return message == null ? null : message.substring(0, Math.min(300, message.length()));
        } catch (Exception e) {
            return null;
        }
    }

    private RestClient client() {
        RestClient c = aiClient;
        if (c == null) {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(properties.getAiConnectTimeoutMs());
            factory.setReadTimeout(properties.getAiReadTimeoutMs());
            c = restClientBuilder.clone()
                    .baseUrl(properties.getAiBaseUrl().replaceAll("/+$", ""))
                    .requestFactory(factory)
                    .build();
            aiClient = c;
        }
        return c;
    }

    /** The answer must be the SOMALUS envelope for this patient: patient_id, chart, story (patient, events). */
    private JsonNode validatePrepared(String answer, String exportPatientId) {
        JsonNode root;
        try {
            root = objectMapper.readTree(answer);
        } catch (Exception e) {
            throw new StoryException("validation", HttpStatus.BAD_GATEWAY, "The AI service answer is not valid JSON.");
        }
        JsonNode story = root.path("story");
        boolean ok = root.isObject()
                && exportPatientId.equals(text(root.path("patient_id")))
                && root.path("chart").isObject()
                && story.isObject()
                && story.path("patient").isObject()
                && exportPatientId.equals(text(story.path("patient").path("id")))
                && story.path("events").isArray();
        if (!ok) {
            throw new StoryException("validation", HttpStatus.BAD_GATEWAY,
                    "The AI service answer is incomplete or belongs to another patient.");
        }
        return root;
    }

    // ---- files -----------------------------------------------------------------------------------------

    private Path operationDir(String artifactId) {
        Path root = Paths.get(properties.getFilesDir()).toAbsolutePath().normalize();
        Path dir = root.resolve(OPERATIONS_DIR).resolve(artifactId).normalize();
        if (!dir.startsWith(root)) {
            throw new StoryException("storage", HttpStatus.INTERNAL_SERVER_ERROR, "Invalid Story location.");
        }
        return dir;
    }

    /** Written to a hidden temp file, then moved without replacing: a reader never sees half a file. */
    private static void writeNew(Path file, byte[] content) throws IOException {
        Path tmp = file.resolveSibling("." + file.getFileName() + ".tmp");
        Files.write(tmp, content, java.nio.file.StandardOpenOption.CREATE_NEW);
        try {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file);   // still refuses to replace an existing file
        }
    }

    private void writeOperation(Path dir, String id, Long encounterId, Long patientId, String status, String failedStage,
                                String encounterFile) throws IOException {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("operationId", id);
        op.put("encounterId", encounterId);
        op.put("patientId", patientId);
        op.put("facilityId", SecurityUtils.getCurrentUserFacility().orElse(null));
        op.put("createdBy", SecurityUtils.getCurrentUserLogin().orElse(null));
        op.put("createdAt", Instant.now().toString());
        op.put("status", status);
        if (failedStage != null) {
            op.put("failedStage", failedStage);
        }
        op.put("encounterFile", encounterFile);   // the saved export this story was built from
        if (COMPLETE.equals(status)) {
            op.put("preparedFile", PREPARED_FILE);
        }
        writeNew(dir.resolve(OPERATION_FILE), objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(op));
    }

    private void markFailed(Path dir, String id, Long encounterId, Long patientId, String stage, String encounterFile) {
        try {
            if (!Files.exists(dir.resolve(OPERATION_FILE))) {
                writeOperation(dir, id, encounterId, patientId, "FAILED", stage, encounterFile);
            }
        } catch (Exception e) {
            LOG.warn("[STORY] operation={} failure not recorded", id);
        }
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() || n.asText().isBlank() ? null : n.asText();
    }
}
