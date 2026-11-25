package com.dazzle.asklepios.service.dto;

/**
 * A patient's nationality as printed.
 *
 * @param source PROFILE when it is the nationality on the patient's profile, DOCUMENT when it is the issuing
 *               country of the patient's (primary first) identity document; null with an empty nationality
 */
public record PatientNationalityResponse(String nationality, String source) {

    public static final PatientNationalityResponse NONE = new PatientNationalityResponse(null, null);
}
