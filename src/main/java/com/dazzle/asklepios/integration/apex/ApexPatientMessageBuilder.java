package com.dazzle.asklepios.integration.apex;

import com.dazzle.asklepios.domain.ApLovValue;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.repository.ApLovValueRepository;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds the PATIENT_REGISTERED message (version 1.0) agreed with Apex: the "basic data" part of the
 * contract (Demo Hub repo, docs/apex-contract/patient-core.json).
 *
 * Coded values Ask keeps as list-of-value keys (nationality, preferred language) are sent as
 * {"code": value code, "display": display text}, looked up in ap_lov_values.
 */
@Component
public class ApexPatientMessageBuilder {

    public static final String MESSAGE_TYPE = "PATIENT_REGISTERED";
    public static final String VERSION = "1.0";

    private final ApexProperties properties;
    private final ApLovValueRepository lovValues;

    public ApexPatientMessageBuilder(ApexProperties properties, ApLovValueRepository lovValues) {
        this.properties = properties;
        this.lovValues = lovValues;
    }

    public Map<String, Object> build(Patient p, PatientDocument primaryDocument) {
        Map<String, ApLovValue> lov = lookup(p.getNationality(), p.getPreferredLanguage());

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("messageId", UUID.randomUUID().toString());
        message.put("messageType", MESSAGE_TYPE);
        message.put("version", VERSION);
        message.put("sentAt", OffsetDateTime.now().toString());
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("system", "ASK");
        source.put("facilityName", properties.getFacilityName());
        message.put("source", source);

        Map<String, Object> patient = new LinkedHashMap<>();
        patient.put("id", p.getId());
        patient.put("mrn", p.getMedicalRecordNumber());
        patient.put("name", name(p.getFirstName(), p.getSecondName(), p.getThirdName(), p.getLastName()));
        patient.put("nameAr", name(p.getFirstNameSecondaryLang(), p.getSecondNameSecondaryLang(),
                p.getThirdNameSecondaryLang(), p.getLastNameSecondaryLang()));
        patient.put("gender", p.getSexAtBirth() == null ? null : p.getSexAtBirth().name());
        patient.put("dateOfBirth", p.getDateOfBirth() == null ? null : p.getDateOfBirth().toString());
        patient.put("isCitizen", p.getIsCitizen());
        patient.put("nationality", coded(p.getNationality(), lov));
        patient.put("primaryDocument", document(primaryDocument, p.getDocumentId()));

        Map<String, Object> contact = new LinkedHashMap<>();
        contact.put("primaryMobile", international(p.getPrimaryMobileNumber()));
        contact.put("secondaryMobile", international(p.getSecondMobileNumber()));
        contact.put("homePhone", p.getHomePhone());
        contact.put("workPhone", p.getWorkPhone());
        contact.put("email", p.getEmail());
        contact.put("preferredLanguage", coded(p.getPreferredLanguage(), lov));
        contact.put("preferredWayOfContact", p.getPreferredWayOfContact() == null ? null : p.getPreferredWayOfContact().name());
        contact.put("receiveSms", p.getReceiveSms());
        contact.put("receiveEmail", p.getReceiveEmail());
        patient.put("contact", contact);

        Map<String, Object> flags = new LinkedHashMap<>();
        flags.put("isUnknown", p.getIsUnknown());
        flags.put("isPrivatePatient", p.getIsPrivatePatient());
        flags.put("isVerified", p.getIsVerified());
        patient.put("flags", flags);

        message.put("patient", patient);
        message.put("extensions", List.of());
        return message;
    }

    /** One query for all list-of-value keys the message needs. */
    private Map<String, ApLovValue> lookup(String... keys) {
        List<String> wanted = Stream.of(keys).filter(Objects::nonNull).filter(k -> !k.isBlank()).distinct().toList();
        if (wanted.isEmpty()) return Map.of();
        return lovValues.findByKeyIn(wanted).stream()
                .collect(Collectors.toMap(ApLovValue::getKey, Function.identity(), (a, b) -> a));
    }

    private static Map<String, Object> coded(String key, Map<String, ApLovValue> lov) {
        if (key == null || key.isBlank()) return null;
        ApLovValue v = lov.get(key);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("code", v != null && v.getValueCode() != null ? v.getValueCode() : key);
        c.put("display", v == null ? null : v.getLovDisplayVale());
        return c;
    }

    private static Map<String, Object> name(String first, String second, String third, String last) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("first", first);
        n.put("second", second);
        n.put("third", third);
        n.put("last", last);
        return n;
    }

    /** The primary document; if none is saved, the document number kept on the patient (type unknown). */
    private static Map<String, Object> document(PatientDocument d, String patientDocumentId) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (d != null && d.getNumber() != null) {
            m.put("type", d.getType() == null ? null : d.getType().name());
            m.put("number", d.getNumber());
            m.put("issuingCountry", d.getCountryId() == null ? null : Map.of("code", String.valueOf(d.getCountryId())));
            return m;
        }
        if (patientDocumentId != null && !patientDocumentId.isBlank()) {
            m.put("type", null);
            m.put("number", patientDocumentId);
            m.put("issuingCountry", null);
            return m;
        }
        return null;
    }

    /** Ask keeps Saudi mobiles as 05XXXXXXXX; the contract uses +9665XXXXXXXX. Other formats are sent as they are. */
    static String international(String mobile) {
        if (mobile == null || mobile.isBlank()) return null;
        String m = mobile.replaceAll("[\\s-]", "");
        return m.matches("05\\d{8}") ? "+966" + m.substring(1) : m;
    }
}
