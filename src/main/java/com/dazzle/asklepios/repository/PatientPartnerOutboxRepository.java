package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientPartnerOutbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientPartnerOutboxRepository extends JpaRepository<PatientPartnerOutbox, Long> {

    Optional<PatientPartnerOutbox> findByPatientId(Long patientId);

    /** Ids of the patients still waiting to be sent (read once at startup). */
    @Query("select o.patientId from PatientPartnerOutbox o")
    List<Long> findAllPatientIds();

    /**
     * Adds the patient if not there yet, else records the facility of this latest save (kept when unknown).
     * Never fails on a row another save added at the same time, so it cannot break the save it runs in.
     */
    @Modifying
    @Transactional
    @Query(value = "insert into patient_partner_outbox (patient_id, attempts, created_date, facility_id, facility_name) "
            + "values (:patientId, 0, now(), :facilityId, :facilityName) "
            + "on conflict (patient_id) do update set "
            + "facility_id = coalesce(excluded.facility_id, patient_partner_outbox.facility_id), "
            + "facility_name = coalesce(excluded.facility_name, patient_partner_outbox.facility_name)",
            nativeQuery = true)
    void addOrTouch(@Param("patientId") Long patientId, @Param("facilityId") Long facilityId,
                    @Param("facilityName") String facilityName);

    @Modifying
    @Transactional
    @Query("delete from PatientPartnerOutbox o where o.patientId = :patientId")
    void deleteByPatientId(@Param("patientId") Long patientId);
}
