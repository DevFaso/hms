package com.example.hms.enums;

/** Lifecycle of a physical blood unit inside the facility. */
public enum BloodUnitStatus {
    /** On hand, not committed to any patient. */
    AVAILABLE,
    /** Crossmatched against a request and reserved for that patient. */
    CROSSMATCHED,
    /** Released from the lab to the ward for this patient. */
    ISSUED,
    /** Hung and given. Terminal. */
    TRANSFUSED,
    /** Came back unused and is fit to re-enter stock. */
    RETURNED,
    /** Destroyed — breach of cold chain, reaction workup, or damage. Terminal. */
    DISCARDED,
    /** Past its expiry date. Terminal. */
    EXPIRED,
    /**
     * QA D4160 (r81, r82): the bag of a transfusion reaction, kept by the laboratory as evidence for the workup.
     * Never back to stock; destroyed (DISCARDED, with its reason) once the workup is done.
     */
    QUARANTINED
}
