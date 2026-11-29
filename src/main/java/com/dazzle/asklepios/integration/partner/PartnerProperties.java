package com.dazzle.asklepios.integration.partner;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Settings for sending new patients to the partner hospital system ({@code application.integration.partner.*}).
 * Off unless {@code enabled} is true and {@code base-url} is set.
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

    /** Shared key sent in the X-Api-Key header. */
    private String apiKey;

    /** Name of the sending facility, shown to the partner. Optional. */
    private String facilityName;

    /** Saves of one patient within this window are sent as one message (0 = send each save at once). */
    private long coalesceMs = 15000;

    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 10000;

    public boolean isActive() {
        return enabled && baseUrl != null && !baseUrl.isBlank();
    }

    public long getCoalesceMs() { return coalesceMs; }
    public void setCoalesceMs(long coalesceMs) { this.coalesceMs = coalesceMs; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getRegisterPath() { return registerPath; }
    public void setRegisterPath(String registerPath) { this.registerPath = registerPath; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getFacilityName() { return facilityName; }
    public void setFacilityName(String facilityName) { this.facilityName = facilityName; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
}
