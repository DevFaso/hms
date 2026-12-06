package com.example.hmsprobe.identifier;

import java.util.UUID;

/** The target of a JPQL constructor expression. */
public record ProbeNameRow(UUID id, String familyName, String email, String country) {
}
