package com.dazzle.asklepios.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class PartnerInboundKeyFilterTest {

    private MockHttpServletResponse run(PartnerInboundKeyFilter filter, String method, String path, String key,
                                        FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (key != null) {
            request.addHeader(PartnerInboundKeyFilter.KEY_HEADER, key);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void letsTheRightKeyThrough() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        run(new PartnerInboundKeyFilter("s3cret"), "POST", PartnerInboundKeyFilter.VISITS_PATH, "s3cret", chain);
        verify(chain).doFilter(any(), any());
    }

    @Test
    void rejectsAMissingOrWrongKey() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        PartnerInboundKeyFilter filter = new PartnerInboundKeyFilter("s3cret");
        assertThat(run(filter, "POST", PartnerInboundKeyFilter.VISITS_PATH, null, chain).getStatus()).isEqualTo(401);
        assertThat(run(filter, "POST", PartnerInboundKeyFilter.VISITS_PATH, "wrong", chain).getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void closedWhileNoKeyIsSet() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        assertThat(run(new PartnerInboundKeyFilter(""), "POST", PartnerInboundKeyFilter.VISITS_PATH, "", chain)
                .getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void otherRoutesAreNotItsBusiness() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        run(new PartnerInboundKeyFilter("s3cret"), "POST", "/api/patient/patients", null, chain);
        run(new PartnerInboundKeyFilter("s3cret"), "GET", PartnerInboundKeyFilter.VISITS_PATH, null, chain);
        verify(chain, org.mockito.Mockito.times(2)).doFilter(any(), any());
    }
}
