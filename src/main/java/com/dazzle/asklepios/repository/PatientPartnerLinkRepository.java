package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientPartnerLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PatientPartnerLinkRepository extends JpaRepository<PatientPartnerLink, Long> {

    Optional<PatientPartnerLink> findByPatientId(Long patientId);

    /** The partner id is not unique in this table; the newest link wins. */
    Optional<PatientPartnerLink> findFirstByPartnerPatientIdOrderByIdDesc(String partnerPatientId);
}
