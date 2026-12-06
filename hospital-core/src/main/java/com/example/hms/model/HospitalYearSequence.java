package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * The last number handed out in one document series for one hospital in one calendar year: the columns the
 * invoice series (V190) and the credit-note series (V514) share. Each series is its own table and its own entity.
 */
@MappedSuperclass
@Getter
@Setter
@NoArgsConstructor
public abstract class HospitalYearSequence extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    @Column(name = "sequence_year", nullable = false)
    private Integer sequenceYear;

    @Column(name = "last_value", nullable = false)
    private Long lastValue;

    /**
     * Takes the next value of the series of {@code hospital} for {@code year}. A row that was just created (the
     * first number of the year) starts at 1.
     */
    public long advance(UUID hospital, int year) {
        if (hospitalId == null) {
            hospitalId = hospital;
            sequenceYear = year;
        }
        lastValue = (lastValue == null ? 0L : lastValue) + 1;
        return lastValue;
    }
}
