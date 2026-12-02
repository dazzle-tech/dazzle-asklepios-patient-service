package com.dazzle.asklepios.integration.zatca.controller;

import com.dazzle.asklepios.integration.zatca.dto.ZatcaClaimInvoiceResponse;
import com.dazzle.asklepios.integration.zatca.dto.ZatcaSubmissionResponse;
import com.dazzle.asklepios.integration.zatca.service.ZatcaClaimInvoiceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patient")
@RequiredArgsConstructor
public class ZatcaClaimInvoiceController {

    private final ZatcaClaimInvoiceService zatcaClaimInvoiceService;

    /** The settled claim invoice as it would be sent to ZATCA, and the latest attempt. */
    @GetMapping("/internal/zatca/claims/{claimId}/invoice")
    public ZatcaClaimInvoiceResponse getClaimInvoice(@PathVariable Long claimId) {
        return zatcaClaimInvoiceService.preview(claimId);
    }

    @PostMapping("/internal/zatca/claims/{claimId}/invoice")
    public ZatcaSubmissionResponse sendClaimInvoice(@PathVariable Long claimId) {
        return zatcaClaimInvoiceService.send(claimId);
    }
}
