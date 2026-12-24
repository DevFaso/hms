package com.example.hms.service.watch;

import com.example.hms.security.AccountLockListener;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Tells the watch agents that an account was locked: that it happened, never whose. Absent where the agents are off. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchAccountLocks implements AccountLockListener {

    private final WatchActivityLog activityLog;

    @Override
    public void accountLocked() {
        activityLog.noteLock();
    }
}
