package com.example.hms.enums;

/**
 * QA D4803 / D4806 (r82): the document staff checked in person before a parent or guardian is given access to a
 * minor's record, or before an existing account is linked to a new patient record. Only its type and reference
 * are recorded, never an image.
 */
public enum IdentityDocumentType {
    /** Carte nationale d'identité burkinabè (CNIB) or another national identity card. */
    NATIONAL_ID_CARD,
    PASSPORT,
    /** The child's birth certificate (acte de naissance) naming the parent. */
    BIRTH_CERTIFICATE,
    /** Livret de famille. */
    FAMILY_BOOKLET,
    /** A court decision naming the legal guardian (jugement de tutelle). */
    GUARDIANSHIP_ORDER,
    /** Carte consulaire, résident card, or another official document. */
    OTHER_OFFICIAL_DOCUMENT
}
