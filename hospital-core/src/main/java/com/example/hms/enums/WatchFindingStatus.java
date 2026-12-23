package com.example.hms.enums;

/** Where a finding stands between the watch agent and the main agent. */
public enum WatchFindingStatus {
    /** The watch agent reported it. */
    REPORTED,
    /** The main agent asked the watch agent to check it again. */
    CHECKING,
    /** The second check found it again: it is in the workbook. */
    CONFIRMED,
    /** The second check did not find it again: it is not in the workbook. */
    DISMISSED,
    /** A person marked a confirmed finding as fixed. */
    RESOLVED
}
