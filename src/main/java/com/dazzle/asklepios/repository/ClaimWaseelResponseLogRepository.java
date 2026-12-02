package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.ClaimWaseelResponseLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ClaimWaseelResponseLogRepository extends JpaRepository<ClaimWaseelResponseLog, Long> {

    List<ClaimWaseelResponseLog> findByClaimRequestIdOrderByIdDesc(Long claimRequestId);

    Optional<ClaimWaseelResponseLog> findFirstByClaimRequestIdOrderByIdDesc(Long claimRequestId);
}
