package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.CoverageLetter;
import com.dazzle.asklepios.domain.enumeration.CoverageLetterStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface CoverageLetterRepository extends JpaRepository<CoverageLetter, Long> {

    @EntityGraph(attributePaths = {"coveredServices", "coverageAccount"})
    Optional<CoverageLetter> findWithServicesById(Long id);

    @EntityGraph(attributePaths = {"coveredServices", "coverageAccount"})
    Optional<CoverageLetter> findByCoverageAccount_Id(Long patientInsuranceId);

    @EntityGraph(attributePaths = {"coverageAccount"})
    Page<CoverageLetter> findByPatient_Id(Long patientId, Pageable pageable);

    /** Letters the patient can be registered on for the given date. */
    @EntityGraph(attributePaths = {"coveredServices", "coverageAccount"})
    List<CoverageLetter> findByPatient_IdAndStatusAndValidFromLessThanEqualAndValidToGreaterThanEqualOrderByValidToAsc(
            Long patientId,
            CoverageLetterStatus status,
            LocalDate fromDate,
            LocalDate toDate
    );

    boolean existsByPatient_IdAndPayorIdAndReferralIdIgnoreCaseAndStatus(
            Long patientId,
            Long payorId,
            String referralId,
            CoverageLetterStatus status
    );

    boolean existsByPatient_IdAndPayorIdAndReferralIdIgnoreCaseAndStatusAndIdNot(
            Long patientId,
            Long payorId,
            String referralId,
            CoverageLetterStatus status,
            Long id
    );
}
