package com.dazzle.asklepios.integration.story;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Settings of the Story workflow ({@code application.integration.story.*}): where the files are kept and where the
 * SOMALUS AI service (PatientStoryAgent) is. The folder is {@code PATIENTS_FILES_ROOT}; the Windows path is the local
 * development default only.
 */
@Component
@ConfigurationProperties(prefix = "application.integration.story")
public class StoryProperties {

    /**
     * The shared SOMALUS patient storage root ({@code PATIENTS_FILES_ROOT}, the same variable PatientStoryAgent reads).
     * Encounter exports are saved as {root}/{ASKPATID}/{ASKPATID}#{APEXPATID}#{EncounterID}.json; each Story run also
     * gets a folder under {root}/story-operations for its prepared story.
     */
    private String filesDir = "C:\\Users\\SS\\Desktop\\Somalus-Workspace\\somalus-backend\\files\\patients";

    /** PatientStoryAgent root. */
    private String aiBaseUrl = "http://localhost:8037";

    /**
     * PatientStoryAgent's existing patient load endpoint. It reads the saved encounter file from the shared storage root
     * (query: apex_patient_id, encounter_id) and answers with the SOMALUS patient-load envelope.
     */
    private String aiLoadPath = "/api/v1/patients/{askPatientId}/load";

    private int aiConnectTimeoutMs = 3000;

    /** The story runs three AI services, so this is long. */
    private int aiReadTimeoutMs = 300000;

    public String getFilesDir() { return filesDir; }
    public void setFilesDir(String filesDir) { this.filesDir = filesDir; }
    public String getAiBaseUrl() { return aiBaseUrl; }
    public void setAiBaseUrl(String aiBaseUrl) { this.aiBaseUrl = aiBaseUrl; }
    public String getAiLoadPath() { return aiLoadPath; }
    public void setAiLoadPath(String aiLoadPath) { this.aiLoadPath = aiLoadPath; }
    public int getAiConnectTimeoutMs() { return aiConnectTimeoutMs; }
    public void setAiConnectTimeoutMs(int v) { this.aiConnectTimeoutMs = v; }
    public int getAiReadTimeoutMs() { return aiReadTimeoutMs; }
    public void setAiReadTimeoutMs(int v) { this.aiReadTimeoutMs = v; }
}
