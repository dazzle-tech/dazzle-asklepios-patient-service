package com.dazzle.asklepios.integration.apex;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Settings for sending new patients to the Apex hospital system ({@code application.integration.apex.*}).
 * Off unless {@code enabled} is true and {@code base-url} is set.
 */
@Component
@ConfigurationProperties(prefix = "application.integration.apex")
public class ApexProperties {

    /** Master switch. */
    private boolean enabled = false;

    /** Apex receiving API; the message is posted to {base-url}/api/patients. */
    private String baseUrl;

    /** Shared key sent in the X-Api-Key header. */
    private String apiKey;

    /** Name of the sending facility, shown to Apex. Optional. */
    private String facilityName;

    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 10000;

    public boolean isActive() {
        return enabled && baseUrl != null && !baseUrl.isBlank();
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getFacilityName() { return facilityName; }
    public void setFacilityName(String facilityName) { this.facilityName = facilityName; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
}
