package com.dazzle.asklepios.integration.partner;

import com.dazzle.asklepios.client.setup.dto.CountryDTO;
import com.dazzle.asklepios.domain.Address;
import com.dazzle.asklepios.domain.AddressLocation;
import com.dazzle.asklepios.domain.ApLovValue;
import com.dazzle.asklepios.domain.NextOfKin;
import com.dazzle.asklepios.domain.Patient;
import com.dazzle.asklepios.domain.PatientDocument;
import com.dazzle.asklepios.domain.PatientInsurance;
import com.dazzle.asklepios.repository.ApLovValueRepository;
import com.dazzle.asklepios.service.helper.CountryHelper;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds the PATIENT_REGISTERED / PATIENT_UPDATED message (version 1.0) agreed with the partner hospital system:
 * the basic data under "patient" and the demographic details under "otherDetails".
 *
 * Coded values Ask keeps as list-of-value keys (nationality, language, marital status, ...) are sent as
 * {"code": the LOV key, "display": display text from ap_lov_values}; the partner maps the keys to its own codes.
 */
@Component
public class PartnerPatientMessageBuilder {

    public static final String PATIENT_REGISTERED = "PATIENT_REGISTERED";
    public static final String PATIENT_UPDATED = "PATIENT_UPDATED";
    public static final String VERSION = "1.0";

    public static final String OTHER_DETAILS = "otherDetails";
    public static final String INSURANCE = "insurance";

    private final ApLovValueRepository lovValues;
    private final CountryHelper countries;

    public PartnerPatientMessageBuilder(ApLovValueRepository lovValues, CountryHelper countries) {
        this.lovValues = lovValues;
        this.countries = countries;
    }

    /**
     * @param targetPatientId the patient's id in the partner system (from an earlier registration), or null
     *                        when the partner does not know the patient yet
     * @param facilityId      facility the user was logged in to when saving, or null
     * @param facilityName    its name, or null
     */
    public Map<String, Object> build(PartnerPatientData data, String messageType, String targetPatientId,
                                     Long facilityId, String facilityName) {
        Patient p = data.patient();
        Map<String, ApLovValue> lov = lookup(p.getNationality(), p.getPreferredLanguage(), p.getMaritalStatus(),
                p.getReligion(), p.getEthnicity(), p.getOccupation(), p.getEducationalLevel(),
                p.getResponsibleParty(), p.getEmergencyContactRelation());
        Map<Long, Map<String, Object>> countryCache = new HashMap<>();

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("messageId", UUID.randomUUID().toString());
        message.put("messageType", messageType);
        message.put("version", VERSION);
        message.put("sentAt", OffsetDateTime.now().toString());
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("system", "ASK");
        source.put("facilityId", facilityId);
        source.put("facilityName", facilityName);
        message.put("source", source);

        Map<String, Object> patient = new LinkedHashMap<>();
        patient.put("id", p.getId());
        patient.put("targetPatientId", targetPatientId);
        patient.put("mrn", p.getMedicalRecordNumber());
        patient.put("name", name(p.getFirstName(), p.getSecondName(), p.getThirdName(), p.getLastName()));
        patient.put("nameAr", name(p.getFirstNameSecondaryLang(), p.getSecondNameSecondaryLang(),
                p.getThirdNameSecondaryLang(), p.getLastNameSecondaryLang()));
        patient.put("gender", p.getSexAtBirth() == null ? null : p.getSexAtBirth().name());
        patient.put("dateOfBirth", p.getDateOfBirth() == null ? null : p.getDateOfBirth().toString());
        patient.put("isCitizen", p.getIsCitizen());
        patient.put("nationality", coded(p.getNationality(), lov));
        patient.put("primaryDocument", primaryDocument(data.primaryDocument(), p.getDocumentId(), countryCache));

        Map<String, Object> contact = new LinkedHashMap<>();
        contact.put("primaryMobile", international(p.getPrimaryMobileNumber()));
        contact.put("secondaryMobile", international(p.getSecondMobileNumber()));
        contact.put("homePhone", blankToNull(p.getHomePhone()));
        contact.put("workPhone", blankToNull(p.getWorkPhone()));
        contact.put("email", blankToNull(p.getEmail()));   // the partner rejects "" as an invalid e-mail
        contact.put("preferredLanguage", coded(p.getPreferredLanguage(), lov));
        contact.put("preferredWayOfContact", p.getPreferredWayOfContact() == null ? null : p.getPreferredWayOfContact().name());
        contact.put("receiveSms", p.getReceiveSms());
        contact.put("receiveEmail", p.getReceiveEmail());
        patient.put("contact", contact);

        Map<String, Object> flags = new LinkedHashMap<>();
        flags.put("isUnknown", p.getIsUnknown());
        flags.put("isPrivatePatient", Boolean.TRUE.equals(p.getIsPrivatePatient()));
        flags.put("isVerified", p.getIsVerified());
        patient.put("flags", flags);

        message.put("patient", patient);
        message.put("extensions", List.of(OTHER_DETAILS, INSURANCE));
        message.put(OTHER_DETAILS, otherDetails(data, lov, countryCache));
        message.put(INSURANCE, data.insurances().stream().map(PartnerPatientMessageBuilder::insurance).toList());
        return message;
    }

    /** One insurance policy of the patient (eligibility details and billing coverages are not sent). */
    private static Map<String, Object> insurance(PatientInsurance i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.getId());
        m.put("isPrimary", Boolean.TRUE.equals(i.getIsPrimary()));
        Map<String, Object> payer = new LinkedHashMap<>();
        payer.put("id", i.getPayorId());
        payer.put("name", blankToNull(i.getPayerName()));
        payer.put("nphiesId", blankToNull(i.getPayerNphiesId()));
        m.put("payer", payer);
        Map<String, Object> tpa = new LinkedHashMap<>();
        tpa.put("name", blankToNull(i.getTpaName()));
        tpa.put("nphiesId", blankToNull(i.getTpaNphiesId()));
        m.put("tpa", tpa);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("id", i.getPlanId());
        plan.put("code", blankToNull(i.getPlanCode()));
        plan.put("policyClassName", blankToNull(i.getPolicyClassName()));
        plan.put("networkId", blankToNull(i.getNetworkId()));
        m.put("plan", plan);
        m.put("policyNumber", blankToNull(i.getPolicyNumber()));
        m.put("groupNumber", blankToNull(i.getGroupNumber()));
        m.put("groupName", blankToNull(i.getGroupName()));
        m.put("memberCardId", blankToNull(i.getMemberCardId()));
        m.put("sponsorNumber", blankToNull(i.getSponsorNumber()));
        m.put("coverageType", blankToNull(i.getCoverageType()));
        Map<String, Object> holder = new LinkedHashMap<>();
        holder.put("id", i.getPolicyHolderId());
        holder.put("name", blankToNull(i.getPolicyHolderName()));
        holder.put("relationWithSubscriber", blankToNull(i.getRelationWithSubscriber()));
        m.put("policyHolder", holder);
        m.put("issueDate", i.getIssueDate() == null ? null : i.getIssueDate().toString());
        m.put("expirationDate", i.getExpirationDate() == null ? null : i.getExpirationDate().toString());
        m.put("benefitStartDate", i.getBenefitStartDate() == null ? null : i.getBenefitStartDate().toString());
        m.put("benefitEndDate", i.getBenefitEndDate() == null ? null : i.getBenefitEndDate().toString());
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("patientShare", i.getPatientShare());
        limits.put("maxLimit", i.getMaxLimit());
        limits.put("defaultCopaymentPercent", i.getDefaultCopaymentPercent());
        limits.put("defaultMaximumCopayment", i.getDefaultMaximumCopayment());
        limits.put("gpVisitCopay", i.getGpVisitCopay());
        limits.put("specialistVisitsLimit", i.getSpecialistVisitsLimit());
        limits.put("remainingBenefits", i.getRemainingBenefits());
        limits.put("remainingDeductibles", i.getRemainingDeductibles());
        m.put("limits", limits);
        Map<String, Object> eligibility = new LinkedHashMap<>();
        eligibility.put("status", blankToNull(i.getEligibilityStatus()));
        eligibility.put("inforce", blankToNull(i.getInforce()));
        eligibility.put("siteEligibility", blankToNull(i.getSiteEligibility()));
        eligibility.put("lastCheckedAt", i.getLastEligibilitySyncedAt() == null ? null
                : i.getLastEligibilitySyncedAt().toString());
        m.put("eligibility", eligibility);
        return m;
    }

    private Map<String, Object> otherDetails(PartnerPatientData data, Map<String, ApLovValue> lov,
                                             Map<Long, Map<String, Object>> countryCache) {
        Patient p = data.patient();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("maritalStatus", coded(p.getMaritalStatus(), lov));
        d.put("religion", coded(p.getReligion(), lov));
        d.put("ethnicity", coded(p.getEthnicity(), lov));
        d.put("occupation", coded(p.getOccupation(), lov));
        d.put("educationalLevel", coded(p.getEducationalLevel(), lov));
        d.put("bloodGroup", p.getBloodGroup() == null ? null : p.getBloodGroup().name());
        d.put("responsibleParty", displayOrKey(p.getResponsibleParty(), lov));
        d.put("previousId", blankToNull(p.getPreviousId()));
        d.put("archivingNumber", blankToNull(p.getArchivingNumber()));
        d.put("address", address(data.currentAddress()));
        d.put("emergencyContact", emergencyContact(p, lov));
        d.put("nextOfKin", data.nextOfKin().stream().map(PartnerPatientMessageBuilder::kin).toList());
        d.put("documents", data.documents().stream()
                .filter(doc -> doc.getNumber() != null)
                .map(doc -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("type", doc.getType() == null ? null : doc.getType().name());
                    m.put("number", doc.getNumber());
                    m.put("issuingCountry", country(doc.getCountryId(), countryCache));
                    m.put("isPrimary", Boolean.TRUE.equals(doc.getIsPrimary()));
                    return m;
                })
                .toList());
        return d;
    }

    private static Map<String, Object> address(Address a) {
        if (a == null) return null;
        AddressLocation loc = a.getLocationJson();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("country", loc == null || loc.getCountry() == null ? null
                : place(loc.getCountry().getCode(), loc.getCountry().getId(), loc.getCountry().getName()));
        m.put("district", loc == null || loc.getDistrict() == null ? null
                : place(loc.getDistrict().getCode(), loc.getDistrict().getId(), loc.getDistrict().getName()));
        m.put("community", loc == null || loc.getCommunity() == null ? null
                : place(null, loc.getCommunity().getId(), loc.getCommunity().getName()));
        m.put("area", loc == null || loc.getArea() == null ? null
                : place(null, loc.getArea().getId(), loc.getArea().getName()));
        m.put("streetName", a.getStreetName());
        m.put("houseApartmentNumber", blankToNull(a.getHouseApartmentNumber()));
        m.put("postalZipCode", blankToNull(a.getPostalZipCode()));
        m.put("additionalAddressLine", blankToNull(a.getAdditionalAddressLine()));
        return m;
    }

    /** Ask keeps no code for communities and areas, so their id is sent as the code. */
    private static Map<String, Object> place(String code, Long id, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code != null && !code.isBlank() ? code : id == null ? null : String.valueOf(id));
        m.put("display", name);
        return m;
    }

    private static Map<String, Object> emergencyContact(Patient p, Map<String, ApLovValue> lov) {
        if (blankToNull(p.getEmergencyContactName()) == null && blankToNull(p.getEmergencyContactPhone()) == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", blankToNull(p.getEmergencyContactName()));
        Map<String, Object> relation = coded(p.getEmergencyContactRelation(), lov);
        m.put("relationship", relation == null ? null : relation.get("code"));
        m.put("phone", international(p.getEmergencyContactPhone()));
        return m;
    }

    private static Map<String, Object> kin(NextOfKin k) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", k.getName());
        m.put("relationship", k.getRelationship() == null ? null : k.getRelationship().name());
        m.put("mobileNumber", international(k.getMobileNumber()));
        m.put("telephone", blankToNull(k.getTelephone()));
        m.put("email", blankToNull(k.getEmail()));
        m.put("address", blankToNull(k.getAddress()));
        return m;
    }

    /** Issuing country as {code, display} from setup-service; the bare id if setup-service cannot say. */
    private Map<String, Object> country(Long countryId, Map<Long, Map<String, Object>> cache) {
        if (countryId == null) return null;
        return cache.computeIfAbsent(countryId, id -> {
            Map<String, Object> m = new LinkedHashMap<>();
            try {
                CountryDTO c = countries.getCountryOrThrow(id);
                m.put("code", c.code() != null && !c.code().isBlank() ? c.code() : String.valueOf(id));
                m.put("display", c.name() == null ? null : readable(c.name().name()));
            } catch (Exception e) {
                m.put("code", String.valueOf(id));
                m.put("display", null);
            }
            return m;
        });
    }

    /** SAUDI_ARABIA -> Saudi Arabia. */
    static String readable(String enumName) {
        return Stream.of(enumName.toLowerCase(Locale.ROOT).split("_"))
                .filter(w -> !w.isEmpty())
                .map(w -> Character.toUpperCase(w.charAt(0)) + w.substring(1))
                .collect(Collectors.joining(" "));
    }

    private static String displayOrKey(String key, Map<String, ApLovValue> lov) {
        if (key == null || key.isBlank()) return null;
        ApLovValue v = lov.get(key);
        return v != null && v.getLovDisplayVale() != null ? v.getLovDisplayVale() : key;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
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
        c.put("code", key);   // the LOV key as stored on the patient; the partner maps it
        c.put("display", v == null ? null : v.getLovDisplayVale());
        return c;
    }

    private static Map<String, Object> name(String first, String second, String third, String last) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("first", blankToNull(first));
        n.put("second", blankToNull(second));
        n.put("third", blankToNull(third));
        n.put("last", blankToNull(last));
        return n;
    }

    /** The primary document; if none is saved, the document number kept on the patient (type unknown). */
    private Map<String, Object> primaryDocument(PatientDocument d, String patientDocumentId,
                                                Map<Long, Map<String, Object>> countryCache) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (d != null && d.getNumber() != null) {
            m.put("type", d.getType() == null ? null : d.getType().name());
            m.put("number", d.getNumber());
            m.put("issuingCountry", country(d.getCountryId(), countryCache));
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
