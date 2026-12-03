package com.dazzle.asklepios.integration.waseel.dto.claim;

/** Where the claimed visit was seen: the clinic (encounter department) and the treating doctor. */
public record ClaimEncounterCareResponse(String clinicName, String doctorName) {}
