package com.example.hms.security;

/** Told when wrong passwords lock an account or a sign-in name. It is told nothing about whose. */
@FunctionalInterface
public interface AccountLockListener {

    void accountLocked();
}
