package com.dazzle.asklepios.service.dto;

import java.util.List;

/**
 * The insurance company an invoice is issued to, as its NPHIES payer setup records it: what an insurance
 * invoice or a tax invoice prints and sends about the buyer.
 *
 * @param addressLines head office address, city and postal code, country, phone and email, one per line, empty ones
 *                     left out
 */
public record InsurancePayerCompanyResponse(
        String nphiesId,
        String name,
        String nameAr,
        String vatNumber,
        String commercialRegistrationNo,
        String headOfficeAddress,
        String cityName,
        String postalCode,
        String countryName,
        List<String> addressLines
) {

    /** No insurance company known for the visit. */
    public static final InsurancePayerCompanyResponse NONE =
            new InsurancePayerCompanyResponse(null, null, null, null, null, null, null, null, null, List.of());
}
