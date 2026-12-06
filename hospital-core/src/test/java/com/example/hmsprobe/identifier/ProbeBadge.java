package com.example.hmsprobe.identifier;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

/** A row that reaches a person's identifiers through an association, as a staff row reaches its user's. */
@Entity
@Table(name = "probe_badge")
public class ProbeBadge {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id")
    private ProbePerson person;

    @Column(name = "job_title")
    private String jobTitle;

    protected ProbeBadge() {
    }

    public ProbeBadge(UUID id, ProbePerson person, String jobTitle) {
        this.id = id;
        this.person = person;
        this.jobTitle = jobTitle;
    }

    public UUID getId() {
        return id;
    }

    public ProbePerson getPerson() {
        return person;
    }

    public String getJobTitle() {
        return jobTitle;
    }
}
