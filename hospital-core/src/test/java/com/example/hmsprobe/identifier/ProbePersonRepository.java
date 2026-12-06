package com.example.hmsprobe.identifier;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** One query per projection form the application's repositories use on identifier columns. */
public interface ProbePersonRepository extends JpaRepository<ProbePerson, UUID> {

    /** A closed interface projection, selected by alias. */
    interface NameView {
        UUID getId();

        String getFamilyName();

        String getEmail();
    }

    @Query("SELECT new com.example.hmsprobe.identifier.ProbeNameRow(p.id, p.familyName, p.email, p.country) "
        + "FROM ProbePerson p WHERE p.id = :id")
    List<ProbeNameRow> constructorExpression(@Param("id") UUID id);

    @Query("SELECT p.familyName FROM ProbePerson p WHERE p.id = :id")
    Optional<String> scalar(@Param("id") UUID id);

    @Query("SELECT DISTINCT p.id, p.familyName, p.email, p.country FROM ProbePerson p ORDER BY p.id")
    List<Object[]> distinctArray(Pageable pageable);

    @Query("SELECT p.id AS id, p.familyName AS familyName, p.email AS email FROM ProbePerson p WHERE p.id IN :ids")
    List<NameView> interfaceProjection(@Param("ids") Collection<UUID> ids);

    @Query(value = "SELECT family_name FROM probe_person WHERE id = :id", nativeQuery = true)
    String nativeScalar(@Param("id") UUID id);
}
