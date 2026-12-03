package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PartnerInboundVisit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PartnerInboundVisitRepository extends JpaRepository<PartnerInboundVisit, Long> {

    Optional<PartnerInboundVisit> findByPartnerEncounterId(String partnerEncounterId);

    /** The partner's visits of one Ask patient, newest first. */
    List<PartnerInboundVisit> findByPatientIdOrderByLastReceivedAtDesc(Long patientId);
}
