package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.TeleconsultationRequest;
import com.dazzle.asklepios.domain.enumeration.TeleconsultationRequestStatus;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TeleconsultationRequestRepository
        extends JpaRepository<TeleconsultationRequest, Long>, JpaSpecificationExecutor<TeleconsultationRequest> {

    boolean existsByPatient_IdAndDepartmentIdAndStatusIn(
            Long patientId,
            Long departmentId,
            Collection<TeleconsultationRequestStatus> statuses
    );
}
