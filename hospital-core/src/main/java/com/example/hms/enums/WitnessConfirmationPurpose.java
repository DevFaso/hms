package com.example.hms.enums;

/**
 * What a witness's confirmation was given for (V676). A confirmation answers only the question it was given
 * for: one typed at the bedside for a dose never stands for a movement of the pharmacy's stock, nor the reverse.
 */
public enum WitnessConfirmationPurpose {
    /** A movement of controlled stock at the pharmacy (a fill, a receipt, a destruction, an adjustment). */
    STOCK_MOVEMENT,
    /** A controlled dose given at the bedside. */
    ADMINISTRATION
}
