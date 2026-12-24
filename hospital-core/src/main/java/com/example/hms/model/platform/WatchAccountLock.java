package com.example.hms.model.platform;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/** An account was locked, on whichever server (V776): when, and nothing else. Never whose. */
@Entity
@Table(name = "watch_account_locks", schema = "platform")
@Getter
@NoArgsConstructor
public class WatchAccountLock {

    @Id
    private UUID id;

    @Column(name = "locked_at", nullable = false)
    private LocalDateTime lockedAt;
}
