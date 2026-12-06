package com.example.hmsprobe.identifier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

/** Identifier columns reached through an association. */
public interface ProbeBadgeRepository extends JpaRepository<ProbeBadge, UUID> {

    /** An open projection: the expression reads the loaded entity. */
    interface BadgeView {
        @Value("#{target.person.email}")
        String getPersonEmail();

        @Value("#{target.person.familyName}")
        String getPersonFamilyName();
    }

    @Query("SELECT b.id, b.person.familyName, b.person.email, b.jobTitle FROM ProbeBadge b ORDER BY b.id")
    List<Object[]> arrayThroughAssociation(Pageable pageable);

    List<BadgeView> findAllByJobTitle(String jobTitle);
}
