package com.incidentops.repository;

import com.incidentops.domain.DiagnosticEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DiagnosticEntryRepository extends JpaRepository<DiagnosticEntry, Long> {

    List<DiagnosticEntry> findByIncidentIdOrderByCreatedAtAscIdAsc(Long incidentId);

    Optional<DiagnosticEntry> findFirstByIncidentIdAndNormalizedActionOrderByCreatedAtDescIdDesc(
            Long incidentId,
            String normalizedAction
    );

    @Query("""
            SELECT d.incident.id AS incidentId, COUNT(d.id) AS count
            FROM DiagnosticEntry d
            WHERE d.incident.id IN :incidentIds
            GROUP BY d.incident.id
            """)
    List<IncidentDiagnosticCount> countByIncidentIds(@Param("incidentIds") Collection<Long> incidentIds);

    interface IncidentDiagnosticCount {
        Long getIncidentId();

        long getCount();
    }
}
