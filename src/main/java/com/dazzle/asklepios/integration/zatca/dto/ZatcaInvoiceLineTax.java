package com.dazzle.asklepios.integration.zatca.dto;

/**
 * The tax setup that priced one invoice line of the visit, shown beside the line's ZATCA VAT category.
 *
 * @param taxCode null when no tax setup applied to the line
 * @param taxName null when no tax setup applied, or when the setup could not be read
 */
public record ZatcaInvoiceLineTax(String itemCode, Long taxId, String taxCode, String taxName) {}
