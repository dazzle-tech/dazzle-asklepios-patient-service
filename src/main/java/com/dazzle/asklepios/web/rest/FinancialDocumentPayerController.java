package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.service.InsurancePayerCompanyService;
import com.dazzle.asklepios.service.dto.InsurancePayerCompanyResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patient")
@RequiredArgsConstructor
public class FinancialDocumentPayerController {

    private final InsurancePayerCompanyService insurancePayerCompanyService;

    /** The insurance company the invoice is issued to, from the NPHIES payer setup; all fields empty when the visit has none. */
    @GetMapping("/financial-documents/{id}/payer-company")
    public InsurancePayerCompanyResponse getPayerCompany(@PathVariable Long id) {
        return insurancePayerCompanyService.forInvoice(id).orElse(InsurancePayerCompanyResponse.NONE);
    }
}
