package com.example.hms.payload.dto.mortality;

import java.util.List;

/**
 * Deaths per calendar month at one hospital, oldest month first: the trend beside the register.
 *
 * <p>Totals only, no death record and no patient. Each month's two figures are the register's
 * own for that month ({@link MortalityRegisterDTO#getDeathsAfterLiveBirth()} and
 * {@link MortalityRegisterDTO#getStillbirths()}), computed by the same code, so a bar never
 * disagrees with the register read for the same month: a record entered in error is in neither, a
 * disputed death stays counted until its outcome, and a stillbirth is counted once.
 *
 * @param months one row per calendar month, the current month last
 */
public record MonthlyDeathsDTO(List<MonthDeaths> months) {

    /**
     * @param month                yyyy-MM
     * @param deathsAfterLiveBirth death records of the month that are not stillbirths
     * @param stillbirths          stillbirths of the month, whatever their gestation, each counted once
     */
    public record MonthDeaths(String month, int deathsAfterLiveBirth, int stillbirths) { }
}
