package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientEncounterExport;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientEncounterExportRepository extends JpaRepository<PatientEncounterExport, Long> {

    Optional<PatientEncounterExport> findByEncounterId(Long encounterId);

    /** The next change number (database sequence): every (re)closed visit takes one. */
    @Query(value = "select nextval('patient_encounter_export_change_seq')", nativeQuery = true)
    Long nextChangeSeq();

    /** Visits closed or changed after a change number, oldest first (the pull API). */
    List<PatientEncounterExport> findByChangeSeqGreaterThanOrderByChangeSeqAsc(Long changeSeq, Pageable page);
}
