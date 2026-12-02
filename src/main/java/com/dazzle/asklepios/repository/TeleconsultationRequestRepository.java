package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.TeleconsultationRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TeleconsultationRequestRepository
    extends JpaRepository<TeleconsultationRequest, Long>, JpaSpecificationExecutor<TeleconsultationRequest> {
}
