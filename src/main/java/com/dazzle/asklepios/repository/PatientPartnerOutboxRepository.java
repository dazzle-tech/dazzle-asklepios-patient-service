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
     * Adds the patient if not there yet. Never fails on a row another save added at the same time, so it
     * cannot break the save it runs in.
     */
    @Modifying
    @Transactional
    @Query(value = "insert into patient_partner_outbox (patient_id, attempts, created_date) "
            + "values (:patientId, 0, now()) on conflict (patient_id) do nothing", nativeQuery = true)
    void addIfMissing(@Param("patientId") Long patientId);

    @Modifying
    @Transactional
    @Query("delete from PatientPartnerOutbox o where o.patientId = :patientId")
    void deleteByPatientId(@Param("patientId") Long patientId);
}
