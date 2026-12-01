package com.dazzle.asklepios.client.setup;

import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import com.dazzle.asklepios.config.SetupServiceFeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "setupServiceClient", url = "${service.asklepios-setup-service-url}", configuration = SetupServiceFeignConfig.class)
public interface FollowUpSetupClient {

    /** 200 with the most specific active follow up setup, 204 when none applies. */
    @GetMapping("/api/setup/follow-up-setup/resolve")
    ResponseEntity<FollowUpSetupDTO> resolve(
            @RequestParam("billingType") String billingType,
            @RequestParam(value = "payorId", required = false) Long payorId,
            @RequestParam("departmentId") Long departmentId
    );

    /** Same, for the follow up setup of one service (its follow up discount). */
    @GetMapping("/api/setup/follow-up-setup/resolve")
    ResponseEntity<FollowUpSetupDTO> resolveForService(
            @RequestParam("billingType") String billingType,
            @RequestParam(value = "payorId", required = false) Long payorId,
            @RequestParam("departmentId") Long departmentId,
            @RequestParam("serviceId") Long serviceId
    );
}
