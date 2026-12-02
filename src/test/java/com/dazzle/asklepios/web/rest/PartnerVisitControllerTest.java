package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.integration.encounterexport.VisitExportService;
import com.dazzle.asklepios.integration.encounterexport.VisitExportService.PulledVisit;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PartnerVisitControllerTest {

    private final VisitExportService visits = mock(VisitExportService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PartnerVisitController(visits)).build();
    private final PulledVisit visit = new PulledVisit(7L, 20L, 1014L, "88231", Instant.parse("2026-12-02T08:00:00Z"),
            Map.of("messageType", "ENCOUNTER_CLOSED"));

    @Test
    void listsTheVisitsAfterAChangeNumber() throws Exception {
        when(visits.visitsAfter(5L, 50)).thenReturn(List.of(visit));
        mvc.perform(get("/api/patient/partner/visits").param("after", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.nextAfter").value(7))
                .andExpect(jsonPath("$.visits[0].encounterId").value(20))
                .andExpect(jsonPath("$.visits[0].partnerPatientId").value("88231"))
                .andExpect(jsonPath("$.visits[0].message.messageType").value("ENCOUNTER_CLOSED"));
    }

    @Test
    void nothingNewKeepsTheSameCursor() throws Exception {
        when(visits.visitsAfter(9L, 50)).thenReturn(List.of());
        mvc.perform(get("/api/patient/partner/visits").param("after", "9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0))
                .andExpect(jsonPath("$.nextAfter").value(9));
    }

    @Test
    void oneVisitOrNotFound() throws Exception {
        when(visits.visit(20L)).thenReturn(Optional.of(visit));
        when(visits.visit(21L)).thenReturn(Optional.empty());
        mvc.perform(get("/api/patient/partner/visits/20")).andExpect(status().isOk())
                .andExpect(jsonPath("$.changeSeq").value(7));
        mvc.perform(get("/api/patient/partner/visits/21")).andExpect(status().isNotFound());
    }

    @Test
    void acknowledgesAVisit() throws Exception {
        when(visits.acknowledge(20L, "apex", 7L)).thenReturn(true);
        mvc.perform(post("/api/patient/partner/visits/20/ack").param("consumer", "apex").param("changeSeq", "7"))
                .andExpect(status().isNoContent());
        verify(visits).acknowledge(20L, "apex", 7L);
        mvc.perform(post("/api/patient/partner/visits/99/ack")).andExpect(status().isNotFound());
    }
}
