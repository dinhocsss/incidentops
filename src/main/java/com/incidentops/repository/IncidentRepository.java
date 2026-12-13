package com.incidentops.repository;

import com.incidentops.domain.Incident;
import com.incidentops.domain.IncidentSeverity;
import com.incidentops.domain.IncidentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface IncidentRepository extends JpaRepository<Incident, Long> {

    @Query(
            value = """
                    SELECT i.id
                    FROM Incident i
                    WHERE i.status IN :statuses
                      AND (:serviceNameLower IS NULL OR LOWER(i.serviceName) = :serviceNameLower)
                      AND (:severity IS NULL OR i.severity = :severity)
                    ORDER BY CASE i.severity
                        WHEN com.incidentops.domain.IncidentSeverity.CRITICAL THEN 1
                        WHEN com.incidentops.domain.IncidentSeverity.HIGH THEN 2
                        WHEN com.incidentops.domain.IncidentSeverity.MEDIUM THEN 3
                        WHEN com.incidentops.domain.IncidentSeverity.LOW THEN 4
                        ELSE 5
                    END ASC,
                    i.createdAt DESC,
                    i.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(i.id)
                    FROM Incident i
                    WHERE i.status IN :statuses
                      AND (:serviceNameLower IS NULL OR LOWER(i.serviceName) = :serviceNameLower)
                      AND (:severity IS NULL OR i.severity = :severity)
                    """
    )
    Page<Long> findOpenIncidentIds(
            @Param("statuses") Collection<IncidentStatus> statuses,
            @Param("serviceNameLower") String serviceNameLower,
            @Param("severity") IncidentSeverity severity,
            Pageable pageable
    );

    @Query("""
            SELECT DISTINCT i
            FROM Incident i
            LEFT JOIN FETCH i.tags
            WHERE i.id IN :ids
            """)
    List<Incident> findAllWithTagsByIdIn(@Param("ids") Collection<Long> ids);

    @Query("""
            SELECT DISTINCT i
            FROM Incident i
            LEFT JOIN FETCH i.tags
            WHERE i.id = :id
            """)
    Optional<Incident> findWithTagsById(@Param("id") Long id);

    @Query("""
            SELECT DISTINCT i
            FROM Incident i
            LEFT JOIN FETCH i.tags
            WHERE i.status = com.incidentops.domain.IncidentStatus.RESOLVED
              AND (:serviceNameLower IS NULL OR LOWER(i.serviceName) = :serviceNameLower)
              AND (:errorCodeLower IS NULL OR LOWER(i.errorCode) = :errorCodeLower)
            """)
    List<Incident> findResolvedWithTags(
            @Param("serviceNameLower") String serviceNameLower,
            @Param("errorCodeLower") String errorCodeLower
    );
}
