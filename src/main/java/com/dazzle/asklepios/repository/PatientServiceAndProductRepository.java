package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.PatientServiceAndProduct;
import com.dazzle.asklepios.domain.enumeration.BillingItemTypes;
import com.dazzle.asklepios.domain.enumeration.PaymentStatus;
import com.dazzle.asklepios.domain.enumeration.ServiceSource;
import com.dazzle.asklepios.domain.enumeration.waseelIntegration.PreAuthorizationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PatientServiceAndProductRepository
        extends JpaRepository<PatientServiceAndProduct, Long>,
        JpaSpecificationExecutor<PatientServiceAndProduct>,
        PatientServiceAndProductRepositoryCustom {

    Page<PatientServiceAndProduct> findAllByEncounterId(Long encounterId, Pageable pageable);

    Page<PatientServiceAndProduct> findAllByEncounterIdAndPaymentStatusNot(
            Long encounterId,
            PaymentStatus paymentStatus,
            Pageable pageable
    );

    Page<PatientServiceAndProduct> findAllByPatientId(Long patientId, Pageable pageable);

    Page<PatientServiceAndProduct> findAllByPatientIdAndPaymentStatusNot(
            Long patientId,
            PaymentStatus paymentStatus,
            Pageable pageable
    );

    boolean existsByPatientIdAndEncounterIdAndDiagnosticTestIdAndIsBilledTrue(
            Long patientId,
            Long encounterId,
            Long diagnosticTestId
    );

    int deleteByPatientIdAndEncounterIdAndDiagnosticTestIdAndIsBilledFalse(
            Long patientId,
            Long encounterId,
            Long diagnosticTestId
    );

    Page<PatientServiceAndProduct> findAllByEncounterIdAndServiceSourceAndSourceId(
            Long encounterId,
            ServiceSource serviceSource,
            Long sourceId,
            Pageable pageable
    );

    Page<PatientServiceAndProduct> findAllByEncounterIdAndServiceSourceAndSourceIdAndPaymentStatusNot(
            Long encounterId,
            ServiceSource serviceSource,
            Long sourceId,
            PaymentStatus paymentStatus,
            Pageable pageable
    );

    Optional<PatientServiceAndProduct> findByServiceSourceAndSourceIdAndBillingItemType(
            ServiceSource serviceSource,
            Long sourceId,
            BillingItemTypes billingItemType
    );

    /** Every line of a source that bills more than one line, e.g. a dental procedure on several teeth. */
    List<PatientServiceAndProduct> findAllByServiceSourceAndSourceIdAndBillingItemTypeOrderByIdAsc(
            ServiceSource serviceSource,
            Long sourceId,
            BillingItemTypes billingItemType
    );

    List<PatientServiceAndProduct> findByServiceSourceInAndSourceIdIn(
            Collection<ServiceSource> serviceSources,
            Collection<Long> sourceIds
    );

    List<PatientServiceAndProduct> findByEncounterId(Long encounterId);

    List<PatientServiceAndProduct> findByEncounterIdIn(Collection<Long> encounterIds);

    long countByEncounterId(Long encounterId);

    List<PatientServiceAndProduct> findByEncounterIdAndPreAuthorizationStatus(
            Long encounterId,
            PreAuthorizationStatus preAuthorizationStatus
    );

    /**
     * Items awaiting first Waseel submission for this encounter (not yet linked to a request).
     */
    List<PatientServiceAndProduct> findByEncounterIdAndPreAuthorizationStatusAndPreAuthorizationRequestIdIsNull(
            Long encounterId,
            PreAuthorizationStatus preAuthorizationStatus
    );

    boolean existsByEncounterIdAndPreAuthorizationStatus(
            Long encounterId,
            PreAuthorizationStatus preAuthorizationStatus
    );

    List<PatientServiceAndProduct> findByPaymentId(Long paymentId);

    List<PatientServiceAndProduct> findByEncounterIdAndPaymentIdIsNull(Long encounterId);

    List<PatientServiceAndProduct> findByEncounterIdAndPaymentId(
            Long encounterId,
            Long paymentId
    );

    Optional<PatientServiceAndProduct>
    findFirstByEncounterIdAndBillingItemTypeAndSourceIdAndIsDefaultServiceTrue(
            Long encounterId,
            BillingItemTypes billingItemType,
            Long sourceId
    );

    boolean existsByEncounterIdAndPatientInsuranceIdIsNotNull(Long encounterId);

    List<PatientServiceAndProduct> findByPatientInsuranceId(Long patientInsuranceId);

    List<PatientServiceAndProduct> findByPatientInsuranceIdAndCreatedDateGreaterThanEqual(
            Long patientInsuranceId,
            Instant createdFrom
    );

    boolean existsByEncounterIdAndPatientInsuranceIdIsNotNullAndPreAuthorizationStatusInAndPaymentStatusNot(
            Long encounterId,
            Collection<PreAuthorizationStatus> preAuthorizationStatuses,
            PaymentStatus paymentStatus
    );

    Optional<PatientServiceAndProduct> findFirstByEncounterIdAndPatientInsuranceIdIsNotNullOrderByIdDesc(
            Long encounterId
    );

    boolean existsByEncounterIdAndBillingItemTypeAndBrandMedicationId(
            Long encounterId,
            BillingItemTypes billingItemType,
            Long brandMedicationId
    );

    boolean existsByEncounterIdAndBillingItemTypeAndDiagnosticTestId(
            Long encounterId,
            BillingItemTypes billingItemType,
            Long diagnosticTestId
    );

    boolean existsByEncounterIdAndBillingItemTypeAndServiceId(
            Long encounterId,
            BillingItemTypes billingItemType,
            Long serviceId
    );

    boolean existsByEncounterIdAndBillingItemTypeAndProcedureId(
            Long encounterId,
            BillingItemTypes billingItemType,
            Long procedureId
    );

    List<PatientServiceAndProduct>
    findAllByEncounterIdAndIsDefaultServiceTrueOrderByIdAsc(
            Long encounterId
    );

    List<PatientServiceAndProduct> findByPreAuthorizationRequestId(Long preAuthorizationRequestId);

    @Query("""
            select item
            from PatientServiceAndProduct item
            where item.patientId = :patientId
              and item.patientInsuranceId = :patientInsuranceId
              and exists (
                  select 1
                  from PatientEncounter encounter
                  where encounter.id = item.encounterId
                    and encounter.encounterDate = :encounterDate
              )
            """)
    List<PatientServiceAndProduct> findByPatientInsuranceAndEncounterDate(
            @Param("patientId") Long patientId,
            @Param("patientInsuranceId") Long patientInsuranceId,
            @Param("encounterDate") LocalDate encounterDate
    );

    @Query("""
            select item
            from PatientServiceAndProduct item
            where item.patientId = :patientId
              and exists (
                  select 1
                  from PatientEncounter encounter
                  where encounter.id = item.encounterId
                    and encounter.encounterDate = :encounterDate
              )
            """)
    List<PatientServiceAndProduct> findByPatientAndEncounterDate(
            @Param("patientId") Long patientId,
            @Param("encounterDate") LocalDate encounterDate
    );
}
