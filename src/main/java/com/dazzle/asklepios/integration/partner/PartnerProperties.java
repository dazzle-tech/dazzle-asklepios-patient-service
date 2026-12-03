package com.dazzle.asklepios.integration.partner;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Settings for sending new patients to the partner hospital system ({@code application.integration.partner.*}).
 * Off unless {@code enabled} is true and {@code base-url} is set. On a server they come from the PARTNER_*
 * environment variables (see application.yml). The sending facility is not a setting: it is the facility the
 * user is logged in to.
 *
 * Before sending, Ask logs in to the partner ({@code auth-path}, with Ask's account there) and sends the token
 * it gets in {@code token-header}; the token is kept until shortly before it expires.
 */
@Component
@ConfigurationProperties(prefix = "application.integration.partner")
public class PartnerProperties {

    /** Master switch. */
    private boolean enabled = false;

    /** Partner's API root; the message is posted to {base-url}{register-path}. */
    private String baseUrl;

    /** Path that receives both new and edited patients. */
    private String registerPath = "/HISGateways/patient/register";

    /** Partner's login; answers with the token sent on every message. */
    private String authPath = "/HISGateways/auth/oauth";

    /** Ask's account at the partner: facilityID, userName, password of the login body. */
    private String authFacilityId;
    private String authUsername;
    private String authPassword;

    /** Header that carries the token, and any text before it (the partner wants the bare token). */
    private String tokenHeader = "Authorization";
    private String tokenPrefix = "";

    /** Field of the login answer that holds the token (dotted path); empty = found by common names. */
    private String tokenField;

    /** How long a token is kept when the login answer does not say (expires_in). */
    private long tokenTtlSeconds = 1800;

    /** Saves of one patient within this window are sent as one message (0 = send each save at once). */
    private long coalesceMs = 15000;

    /** Ask facility sent when a save has no logged-in facility, e.g. registration from the mobile app. */
    private Long defaultFacilityId = 1L;

    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 10000;

    /** Read timeout for the visit API: the partner imports the visit (and may register the patient) before answering. */
    private int visitApiReadTimeoutMs = 60000;

    /** true = write every message sent to the log (patient data; local testing only). */
    private boolean logPayload = false;

    /**
     * Partner path each closed visit is posted to, with {patientId} (Ask patient id) and {encounterId} (Ask visit
     * number), e.g. /HISAPI/api/v1/encounter-import/patients/{patientId}/encounters/{encounterId}. Empty = off.
     */
    private String visitApiPath;

    /** true = the partner only checks the visit (?validateOnly=true) and keeps nothing: for the first tests. */
    private boolean visitApiValidateOnly = false;

    public String getVisitApiPath() { return visitApiPath; }
    public void setVisitApiPath(String visitApiPath) { this.visitApiPath = visitApiPath; }
    public boolean isVisitApiValidateOnly() { return visitApiValidateOnly; }
    public void setVisitApiValidateOnly(boolean visitApiValidateOnly) { this.visitApiValidateOnly = visitApiValidateOnly; }
    /** The visit API is used when the partner is set up and a path is given. */
    public boolean isVisitApiOn() { return isActive() && visitApiPath != null && !visitApiPath.isBlank(); }
    /** true = a visit received from the partner also becomes a closed Ask visit (with a past appointment). */
    private boolean inboundCreateVisits = false;

    /** Partner department name (lower case) -> Ask department id, for visits received from the partner. */
    private java.util.Map<String, Long> inboundDepartments = new java.util.HashMap<>();

    /** Ask department for a received visit whose department is not mapped and not found by name. */
    private Long inboundDefaultDepartmentId;

    /**
     * ICD codes (comma separated, first one Ask has wins) used as a received prescription's indication when none of
     * the visit's diagnoses is in Ask. Empty = such prescriptions are not taken.
     */
    private String inboundFallbackIcdCodes;

    public String getInboundFallbackIcdCodes() { return inboundFallbackIcdCodes; }
    public void setInboundFallbackIcdCodes(String inboundFallbackIcdCodes) { this.inboundFallbackIcdCodes = inboundFallbackIcdCodes; }

    /** Time zone of the partner's dates (they come without one). */
    private String inboundTimeZone = "Asia/Riyadh";

    public boolean isInboundCreateVisits() { return inboundCreateVisits; }
    public void setInboundCreateVisits(boolean inboundCreateVisits) { this.inboundCreateVisits = inboundCreateVisits; }
    public java.util.Map<String, Long> getInboundDepartments() { return inboundDepartments; }
    public void setInboundDepartments(java.util.Map<String, Long> inboundDepartments) { this.inboundDepartments = inboundDepartments; }
    public Long getInboundDefaultDepartmentId() { return inboundDefaultDepartmentId; }
    public void setInboundDefaultDepartmentId(Long inboundDefaultDepartmentId) { this.inboundDefaultDepartmentId = inboundDefaultDepartmentId; }
    public String getInboundTimeZone() { return inboundTimeZone; }
    public void setInboundTimeZone(String inboundTimeZone) { this.inboundTimeZone = inboundTimeZone; }

    /** true = keep the JSON of every closed visit (patient_encounter_export), for the pull API and the channels. */
    private boolean visitRecord = false;

    /** Main folder on the shared server; each closed visit goes to <folder>/<askId>/<askId>#<partnerId>#<visit>.json. Empty = off. */
    private String visitFolder;

    /** How often visits not yet delivered to a channel are tried again. */
    private long visitRetryMs = 300000;

    public boolean isVisitRecord() { return visitRecord; }
    public void setVisitRecord(boolean visitRecord) { this.visitRecord = visitRecord; }
    public String getVisitFolder() { return visitFolder; }
    public void setVisitFolder(String visitFolder) { this.visitFolder = visitFolder; }
    public boolean isVisitFolderOn() { return visitFolder != null && !visitFolder.isBlank(); }
    /** Visits are kept when asked for, and always when a channel needs them. */
    public boolean isVisitRecordOn() { return visitRecord || isVisitFolderOn() || isVisitApiOn(); }
    public long getVisitRetryMs() { return visitRetryMs; }
    public void setVisitRetryMs(long visitRetryMs) { this.visitRetryMs = visitRetryMs; }
    public Long getDefaultFacilityId() { return defaultFacilityId; }
    public void setDefaultFacilityId(Long defaultFacilityId) { this.defaultFacilityId = defaultFacilityId; }
    public boolean isLogPayload() { return logPayload; }
    public void setLogPayload(boolean logPayload) { this.logPayload = logPayload; }

    public boolean isActive() {
        return enabled && baseUrl != null && !baseUrl.isBlank();
    }

    /** False = no login: messages go without a token. */
    public boolean isLoginConfigured() {
        return authUsername != null && !authUsername.isBlank();
    }

    public long getCoalesceMs() { return coalesceMs; }
    public void setCoalesceMs(long coalesceMs) { this.coalesceMs = coalesceMs; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getRegisterPath() { return registerPath; }
    public void setRegisterPath(String registerPath) { this.registerPath = registerPath; }
    public String getAuthPath() { return authPath; }
    public void setAuthPath(String authPath) { this.authPath = authPath; }
    public String getAuthFacilityId() { return authFacilityId; }
    public void setAuthFacilityId(String authFacilityId) { this.authFacilityId = authFacilityId; }
    public String getAuthUsername() { return authUsername; }
    public void setAuthUsername(String authUsername) { this.authUsername = authUsername; }
    public String getAuthPassword() { return authPassword; }
    public void setAuthPassword(String authPassword) { this.authPassword = authPassword; }
    public String getTokenHeader() { return tokenHeader; }
    public void setTokenHeader(String tokenHeader) { this.tokenHeader = tokenHeader; }
    public String getTokenPrefix() { return tokenPrefix == null ? "" : tokenPrefix; }
    public void setTokenPrefix(String tokenPrefix) { this.tokenPrefix = tokenPrefix; }
    public String getTokenField() { return tokenField; }
    public void setTokenField(String tokenField) { this.tokenField = tokenField; }
    public long getTokenTtlSeconds() { return tokenTtlSeconds; }
    public void setTokenTtlSeconds(long tokenTtlSeconds) { this.tokenTtlSeconds = tokenTtlSeconds; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public int getVisitApiReadTimeoutMs() { return visitApiReadTimeoutMs; }
    public void setVisitApiReadTimeoutMs(int visitApiReadTimeoutMs) { this.visitApiReadTimeoutMs = visitApiReadTimeoutMs; }
    public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
}
