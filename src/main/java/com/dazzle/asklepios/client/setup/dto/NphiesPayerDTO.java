package com.dazzle.asklepios.client.setup.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** An NPHIES payer from the setup service, with the registration details a tax invoice to it needs. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record NphiesPayerDTO(
        Long id,
        String nphiesId,
        String nameEn,
        String nameAr,
        Boolean isActive,
        String vatRegistrationNo,
        String commercialRegistrationNo,
        String headOfficeAddress,
        String cityName,
        String postalCode,
        String countryName,
        String phone,
        String email
) {}
