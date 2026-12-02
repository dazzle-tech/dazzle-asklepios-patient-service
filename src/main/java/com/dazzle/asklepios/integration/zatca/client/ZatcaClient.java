package com.dazzle.asklepios.integration.zatca.client;

import com.dazzle.asklepios.integration.zatca.config.ZatcaProperties;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaInvoiceRequest;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaLoginRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Calls the EAPI. Every call except login carries the login token in a "token" header.
 * Methods throw {@link org.springframework.web.client.RestClientException} on transport errors or non-2xx responses.
 */
@Slf4j
@Component
public class ZatcaClient {

    private static final String TOKEN_HEADER = "token";

    private final ZatcaProperties properties;
    private final RestClient restClient;

    public ZatcaClient(ZatcaProperties properties) {
        this.properties = properties;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(properties.timeoutSeconds()));
        requestFactory.setReadTimeout(Duration.ofSeconds(properties.timeoutSeconds()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    /** @return the login token as the EAPI returns it */
    public String login() {
        log.debug("[ZATCA] POST /api/Login email={}", properties.email());
        return restClient.post()
                .uri("/api/Login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ZatcaLoginRequest(properties.email(), properties.password()))
                .retrieve()
                .body(String.class);
    }

    /** @return the raw response body, kept as the reference of what the EAPI answered */
    public String postInvoice(String token, ZatcaInvoiceRequest request) {
        log.debug("[ZATCA] POST /api/Zatca docNum={} eInvoiceType={}", request.docNum(), request.eInvoiceType());
        return restClient.post()
                .uri("/api/Zatca")
                .header(TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(String.class);
    }
}
