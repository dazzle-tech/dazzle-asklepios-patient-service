package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientEncounterDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientEncounterDeliveryRepository extends JpaRepository<PatientEncounterDelivery, Long> {

    Optional<PatientEncounterDelivery> findByEncounterIdAndChannel(Long encounterId, String channel);

    List<PatientEncounterDelivery> findByEncounterId(Long encounterId);

    /** Visits a channel still has to deliver, oldest first. */
    @Query("select d.encounterId from PatientEncounterDelivery d where d.channel = :channel and d.status = 'PENDING' order by d.id")
    List<Long> findPendingEncounterIds(@Param("channel") String channel);
}
