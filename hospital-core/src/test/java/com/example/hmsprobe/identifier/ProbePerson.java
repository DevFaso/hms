package com.example.hmsprobe.identifier;

import com.example.hms.security.EncryptedIdentifierConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** A person with two identifier columns under the identifier converter and one plain column. */
@Entity
@Table(name = "probe_person")
public class ProbePerson {

    @Id
    private UUID id;

    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "family_name", columnDefinition = "TEXT")
    private String familyName;

    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "email", columnDefinition = "TEXT")
    private String email;

    @Column(name = "country")
    private String country;

    protected ProbePerson() {
    }

    public ProbePerson(UUID id, String familyName, String email, String country) {
        this.id = id;
        this.familyName = familyName;
        this.email = email;
        this.country = country;
    }

    public UUID getId() {
        return id;
    }

    public String getFamilyName() {
        return familyName;
    }

    public String getEmail() {
        return email;
    }

    public String getCountry() {
        return country;
    }
}
