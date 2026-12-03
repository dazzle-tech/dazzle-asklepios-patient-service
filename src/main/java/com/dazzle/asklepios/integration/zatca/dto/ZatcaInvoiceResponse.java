package com.dazzle.asklepios.integration.zatca.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Response of POST /api/Zatca.
 *
 * @param signedStatus SIGNED or NOT_SIGNED
 * @param zatcaStatus  Queued or Processed
 * @param apiError     SDK validation errors when sdkValid is false, or an internal EAPI error
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ZatcaInvoiceResponse(
        @JsonProperty("DocType") String docType,
        @JsonProperty("InvoiceNum") String invoiceNum,
        @JsonProperty("InvoiceHash") String invoiceHash,
        @JsonProperty("UUID") String uuid,
        @JsonProperty("ICV") String icv,
        @JsonProperty("SDKValid") Boolean sdkValid,
        @JsonProperty("SignedStatus") String signedStatus,
        @JsonProperty("ZatcaStatus") String zatcaStatus,
        @JsonProperty("QrCode") String qrCode,
        @JsonProperty("SysDate") String sysDate,
        @JsonProperty("APIError") String apiError
) {}
