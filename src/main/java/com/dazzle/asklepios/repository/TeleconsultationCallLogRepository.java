package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.TeleconsultationCallLog;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeleconsultationCallLogRepository extends JpaRepository<TeleconsultationCallLog, Long> {

    Optional<TeleconsultationCallLog> findFirstByRequest_IdAndClosedAtIsNullOrderByStartedAtDesc(Long requestId);

    List<TeleconsultationCallLog> findByRequest_IdOrderByStartedAtDesc(Long requestId);
}
