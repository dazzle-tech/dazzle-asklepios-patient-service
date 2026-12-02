package com.dazzle.asklepios.client.setup.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** A tax from the tax setup, as far as the claims screens need it. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TaxDTO(Long id, String code, String name, BigDecimal percentage) {}
