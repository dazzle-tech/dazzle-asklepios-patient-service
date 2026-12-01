package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientEncounterExport;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientEncounterExportRepository extends JpaRepository<PatientEncounterExport, Long> {

    Optional<PatientEncounterExport> findByEncounterId(Long encounterId);

    /** Visits still waiting for their file, oldest first. */
    @Query("select e.encounterId from PatientEncounterExport e where e.status = 'PENDING' order by e.id")
    List<Long> findPendingEncounterIds();
}
