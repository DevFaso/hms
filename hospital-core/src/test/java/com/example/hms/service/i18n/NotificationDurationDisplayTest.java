package com.example.hms.service.i18n;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.utility.DisplayDurations;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Locale;
import static org.assertj.core.api.Assertions.assertThat;

class NotificationDurationDisplayTest {
    @Test void firstDayIsOrdinalOnlyInFrenchSpelledDates() {
        java.time.LocalDate day = java.time.LocalDate.of(2026, 11, 1);
        assertThat(com.example.hms.utility.DisplayDates.date(day, Locale.FRENCH)).isEqualTo("1er nov. 2026");
        assertThat(com.example.hms.utility.DisplayDates.date(day, Locale.ENGLISH)).isEqualTo("Nov 1, 2026");
        assertThat(com.example.hms.utility.DisplayDates.dateTime(day.atTime(15, 4), Locale.FRENCH))
            .isEqualTo("1er nov. 2026, 15:04");
    }
    @Test void boundariesAndLocales() {
        assertThat(DisplayDurations.minutes(59, Locale.FRENCH)).isEqualTo("59 min");
        assertThat(DisplayDurations.minutes(60, Locale.FRENCH)).isEqualTo("1 h 0 min");
        assertThat(DisplayDurations.minutes(2879, Locale.FRENCH)).isEqualTo("47 h 59 min");
        assertThat(DisplayDurations.minutes(2880, Locale.FRENCH)).isEqualTo("2 j 0 h");
        assertThat(DisplayDurations.minutes(10617, Locale.FRENCH)).isEqualTo("7 j 8 h");
        assertThat(DisplayDurations.minutes(10617, Locale.ENGLISH)).isEqualTo("7 d 8 h");
        assertThat(DisplayDurations.minutes(-1, Locale.FRENCH)).isEqualTo("0 min");
        assertThat(DisplayDurations.minutes(10617, null)).isEqualTo("7 d 8 h");
    }
    @Test void projectsOnlyTheRecordedMinuteArgumentOfKnownAlertMessages() {
        NotificationLocalizer localizer = new NotificationLocalizer(TestMessageSources.bundles());
        for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            for (String key : List.of("urgent.alert.unresolved", "urgent.alert.step.cover",
                "urgent.alert.step.lead", "urgent.alert.documenter.waiting")) {
                List<Object> args = List.of("Score 16", "Patient 10617 minutes", "Clinical text 10617 minutes", 10617);
                String rendered = localizer.render(key, args, locale);
                assertThat(rendered).contains(locale.equals(Locale.FRENCH) ? "7 j 8 h" : "7 d 8 h")
                    .contains("Patient 10617 minutes", "Clinical text 10617 minutes")
                    .doesNotContain("__HMS_DURATION_VALUE__");
                assertThat(args.get(3)).isEqualTo(10617);
            }
            for (String key : List.of("urgent.alert.step.grouped", "urgent.alert.documenter.grouped",
                "urgent.alert.step.grouped.unresolved", "urgent.alert.documenter.grouped.unresolved",
                "pro.screening.unresolved")) {
                assertThat(localizer.render(key, List.of(2, "Patient 10617 minutes", 10617), locale))
                    .contains(locale.equals(Locale.FRENCH) ? "7 j 8 h" : "7 d 8 h")
                    .contains("Patient 10617 minutes").doesNotContain("__HMS_DURATION_VALUE__");
            }
            assertThat(localizer.render("urgent.alert.unresolved", List.of("A", "B", "C", 59), locale))
                .contains("59").doesNotContain(" h ");
        }
    }

    @Test void doesNotTouchOtherKeysOrIncompleteOrUnexpectedTemplates() {
        var source = new org.springframework.context.support.StaticMessageSource();
        source.setAlwaysUseMessageFormat(true);
        source.addMessage("other.duration", Locale.FRENCH, "{0} minutes");
        source.addMessage("urgent.alert.unresolved", Locale.FRENCH, "{0} / {3} minutes");
        var localizer = new NotificationLocalizer(source);
        assertThat(localizer.render("other.duration", List.of(10617), Locale.FRENCH)).contains("minutes");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("A", "B", "C", "17"), Locale.FRENCH))
            .isEqualTo("A / 17 minutes");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("A"), Locale.FRENCH)).contains("{3}");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("__HMS_DURATION_VALUE__ minutes", "B", "C", 10617), Locale.FRENCH))
            .isEqualTo("__HMS_DURATION_VALUE__ minutes / 7 j 8 h");
        source.addMessage("urgent.alert.unresolved", Locale.FRENCH, "{3} min.");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("A", "B", "C", 10617), Locale.FRENCH))
            .doesNotContain("__HMS_DURATION_VALUE__").endsWith(" min.");
        Locale spanish = Locale.forLanguageTag("es");
        source.addMessage("urgent.alert.unresolved", spanish, "Desde {3} minutos");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("A", "B", "C", 10617), spanish))
            .isEqualTo("Desde 7 d 8 h");
        source.addMessage("urgent.alert.unresolved", spanish, "For {3} minutes");
        assertThat(localizer.render("urgent.alert.unresolved", List.of("A", "B", "C", 10617), spanish))
            .isEqualTo("For 7 d 8 h");
        source.addMessage("urgent.alert.unresolved.admin", Locale.FRENCH, "Depuis {0} minutes");
        assertThat(localizer.render("urgent.alert.unresolved.admin", List.of(10617), Locale.FRENCH))
            .isEqualTo("Depuis 7 j 8 h");
    }
}
