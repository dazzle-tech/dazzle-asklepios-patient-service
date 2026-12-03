package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.integration.partner.PartnerPatientSender;
import com.dazzle.asklepios.integration.partner.PartnerProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PartnerApiVisitChannelTest {

    private static final String PATH = "/HISAPI/api/v1/encounter-import/patients/{patientId}/encounters/{encounterId}";

    private final PartnerProperties properties = new PartnerProperties();
    private final PartnerPatientSender partner = mock(PartnerPatientSender.class);
    private final PartnerApiVisitChannel channel = new PartnerApiVisitChannel(properties, partner, new ObjectMapper());

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        properties.setBaseUrl("https://partner.example");
        properties.setVisitApiPath(PATH);
    }

    private static Map<String, Object> message() {
        Map<String, Object> encounter = new LinkedHashMap<>();
        encounter.put("encounterNumber", "E00255");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("messageType", "ENCOUNTER_CLOSED");
        m.put("encounter", encounter);
        return m;
    }

    @Test
    void postsTheVisitWithAsksIds() throws Exception {
        String expected = "/HISAPI/api/v1/encounter-import/patients/1251/encounters/E00255";
        when(partner.postJson(eq(expected), anyString()))
                .thenReturn(ResponseEntity.ok("{\"success\":true,\"message\":\"Imported\",\"result\":{\"id\":9}}"));

        VisitDeliveryChannel.Delivered done = channel.deliver(message(), 1251L, null, 20L);

        assertThat(done.location()).isEqualTo(expected);
        assertThat(done.response()).contains("Imported");
        verify(partner).postJson(eq(expected), org.mockito.ArgumentMatchers.contains("\"ENCOUNTER_CLOSED\""));
    }

    @Test
    void validateOnlyWhileTesting() throws Exception {
        properties.setVisitApiValidateOnly(true);
        when(partner.postJson(anyString(), anyString())).thenReturn(ResponseEntity.ok("{\"success\":true}"));

        VisitDeliveryChannel.Delivered done = channel.deliver(message(), 1251L, null, 20L);

        assertThat(done.location()).isEqualTo(
                "validated only: /HISAPI/api/v1/encounter-import/patients/1251/encounters/E00255?validateOnly=true");
    }

    @Test
    void anAnswerWithSuccessFalseIsNotDelivered() throws Exception {
        when(partner.postJson(anyString(), anyString())).thenReturn(ResponseEntity.ok(
                "{\"success\":false,\"message\":\"The encounter message is not valid JSON.\","
                        + "\"detailedMessage\":\"Current JsonReader item is not an object\",\"result\":null}"));

        assertThatThrownBy(() -> channel.deliver(message(), 1251L, null, 20L))
                .hasMessageContaining("not valid JSON").hasMessageContaining("not an object");
    }

    @Test
    void anHttpErrorIsNotDelivered() throws Exception {
        when(partner.postJson(anyString(), anyString())).thenThrow(HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad Request", null,
                "{\"success\":false,\"message\":\"Patient data missing\"}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8));

        assertThatThrownBy(() -> channel.deliver(message(), 1251L, null, 20L))
                .hasMessageContaining("HTTP 400").hasMessageContaining("Patient data missing");
    }

    @Test
    void onOnlyWithThePartnerAndAPath() {
        assertThat(channel.isOn()).isTrue();
        assertThat(channel.needsPartnerPatientId()).isFalse();
        properties.setVisitApiPath(" ");
        assertThat(channel.isOn()).isFalse();
        properties.setVisitApiPath(PATH);
        properties.setEnabled(false);
        assertThat(channel.isOn()).isFalse();
    }
}
