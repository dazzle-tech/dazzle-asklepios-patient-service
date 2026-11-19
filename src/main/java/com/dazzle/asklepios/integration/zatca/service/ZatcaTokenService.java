package com.dazzle.asklepios.integration.zatca.service;

import com.dazzle.asklepios.integration.zatca.client.ZatcaClient;
import com.dazzle.asklepios.integration.zatca.config.ZatcaProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;

/** Logs in to the EAPI once and reuses the token for {@link ZatcaProperties#tokenMinutes()}. */
@Service
@RequiredArgsConstructor
public class ZatcaTokenService {

    private final ZatcaClient zatcaClient;
    private final ZatcaProperties properties;

    private String cachedToken;
    private Instant tokenExpiresAt;

    public synchronized String getToken() {
        if (cachedToken == null || Instant.now().isAfter(tokenExpiresAt)) {
            String token = zatcaClient.login();
            if (token == null || token.isBlank()) {
                throw new IllegalStateException("ZATCA login failed: the EAPI returned no token.");
            }
            cachedToken = token.trim().replace("\"", "");
            tokenExpiresAt = Instant.now().plusSeconds(properties.tokenMinutes() * 60L);
        }
        return cachedToken;
    }

    public synchronized void clearToken() {
        cachedToken = null;
        tokenExpiresAt = null;
    }
}
