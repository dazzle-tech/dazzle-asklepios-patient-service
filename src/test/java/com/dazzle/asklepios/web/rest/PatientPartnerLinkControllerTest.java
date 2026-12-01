package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.domain.PatientPartnerLink;
import com.dazzle.asklepios.repository.PatientPartnerLinkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PatientPartnerLinkControllerTest {

    private final PatientPartnerLinkRepository links = mock(PatientPartnerLinkRepository.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PatientPartnerLinkController(links)).build();
    private final PatientPartnerLink link = PatientPartnerLink.builder()
            .patientId(1251L).partnerPatientId("88231").registrationNumber("R-7").build();

    @Test
    void findsThePartnerIdOfAnAskPatient() throws Exception {
        when(links.findByPatientId(1251L)).thenReturn(Optional.of(link));
        mvc.perform(get("/api/patient/partner-link/by-patient/1251"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.patientId").value(1251))
                .andExpect(jsonPath("$.partnerPatientId").value("88231"));
    }

    @Test
    void findsTheAskPatientOfAPartnerId() throws Exception {
        when(links.findFirstByPartnerPatientIdOrderByIdDesc("88231")).thenReturn(Optional.of(link));
        mvc.perform(get("/api/patient/partner-link/by-partner/88231"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.patientId").value(1251));
    }

    @Test
    void notFoundWhenThePartnerHasNotAcceptedThePatient() throws Exception {
        when(links.findByPatientId(9L)).thenReturn(Optional.empty());
        mvc.perform(get("/api/patient/partner-link/by-patient/9")).andExpect(status().isNotFound());
    }
}
