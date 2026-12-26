package com.example.hms.service.i18n;

import com.example.hms.utility.DisplayDurations;

import com.example.hms.model.Notification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import com.example.hms.utility.DisplayDates;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a notification body in the language of whoever reads it (QA D665).
 *
 * <p>A row written with a message key keeps the key and its arguments; this
 * class renders them in the reader's locale at read time. Rows without a key
 * (written before V225, or free text an administrator typed) show their stored
 * text. An argument that is itself translatable text (a fallback such as
 * "patient") is stored as {@code {"key": "..."}} through {@link #key(String)}
 * and rendered in the same locale.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationLocalizer {

    private static final String KEY = "key";
    private static final String ARGS = "args";
    /** QA D1207: a laboratory value, formatted in the reader's locale when read. */
    private static final String LAB_VALUE = "labValue";
    private static final String UNIT = "unit";
    /** QA D1710: a calendar day, written the reader's way when read ("13 nov. 2026", "Nov 13, 2026"). */
    private static final String DATE = "date";
    private static final String DRUG_NAME_EN = "drugNameEn";
    private static final String DRUG_NAME_DISPLAY = "drugNameDisplay";

    private final MessageSource messageSource;

    /** An argument that is a message key, rendered in the reader's locale. */
    public static Map<String, String> key(String messageKey) {
        return Map.of(KEY, messageKey);
    }

    /**
     * An argument that is a message key with its own arguments (QA D665: an
     * obstetric alert sentence inside the notice), rendered in the reader's locale.
     */
    public static Map<String, Object> key(String messageKey, Object[] args) {
        if (args == null) {
            return Map.of(KEY, messageKey);
        }
        return Map.of(KEY, messageKey, ARGS, storable(args));
    }

    /**
     * QA D1207 (round 22): a laboratory value as an argument, kept raw and
     * formatted in the READER's locale when the notification is read ("2.3" in
     * English, "2,3" in French). It was formatted in the staff locale before
     * the reader was known, so an English reader got "Kaliémie 2,3 mmol/L".
     *
     * @param raw  the value as the laboratory reported it ("2.3", "&lt;0.5", "Positif")
     * @param unit its unit, or {@code null}
     */
    public static Map<String, String> labValue(String raw, String unit) {
        Map<String, String> arg = new java.util.LinkedHashMap<>();
        arg.put(LAB_VALUE, raw == null ? "" : raw);
        if (unit != null && !unit.isBlank()) {
            arg.put(UNIT, unit);
        }
        return java.util.Collections.unmodifiableMap(arg);
    }

    /** A {@link #labValue} argument rendered in {@code locale}; {@code null} when {@code arg} is not one. */
    static String renderLabValue(Object arg, Locale locale) {
        if (arg instanceof Map<?, ?> map && map.get(LAB_VALUE) instanceof String raw) {
            String value = com.example.hms.utility.DisplayNumbers.labValue(raw, locale);
            return map.get(UNIT) instanceof String unit && !unit.isBlank() ? value + " " + unit : value;
        }
        return null;
    }

    /**
     * QA D1710 (round 46): a calendar day as an argument, kept as ISO and
     * written in the READER's locale when the text is read. The "note to sign"
     * item stored {@code LocalDate.toString()}, so a French doctor read
     * "la visite du 2026-11-13". A {@link LocalDate} handed to {@link #storable}
     * is stored this way too, so no day can reach a stored text raw.
     */
    public static Map<String, String> date(LocalDate day) {
        return Map.of(DATE, day == null ? "" : day.toString());
    }

    /** A {@link #date} argument rendered in {@code locale}; {@code null} when {@code arg} is not one. */
    static String renderDate(Object arg, Locale locale) {
        if (arg instanceof Map<?, ?> map && map.get(DATE) instanceof String iso) {
            if (iso.isBlank()) {
                return DisplayDates.date(null, locale);
            }
            try {
                return DisplayDates.date(LocalDate.parse(iso), locale);
            } catch (java.time.format.DateTimeParseException ex) {
                return iso;
            }
        }
        return null;
    }

    /** Catalogue names stay structured until the actual recipient reads the notification. */
    public static Map<String, String> drugName(com.example.hms.model.medication.MedicationCatalogItem item) {
        String english = com.example.hms.utility.DrugDisplayNames.forReader(item, Locale.ENGLISH);
        String display = com.example.hms.utility.DrugDisplayNames.forReader(item, Locale.FRENCH);
        if (english == null && display == null) return key("inventory.lowStock.unknown");
        return Map.of(DRUG_NAME_EN, english == null ? "" : english, DRUG_NAME_DISPLAY, display == null ? "" : display);
    }

    /** {@code arg} as a reader in {@code locale} sees it: a lab value or a day written their way, else itself. */
    static Object renderValue(Object arg, Locale locale) {
        if (arg instanceof Map<?, ?> map && map.get(DRUG_NAME_EN) instanceof String english
            && map.get(DRUG_NAME_DISPLAY) instanceof String display) {
            return locale != null && "en".equals(locale.getLanguage()) ? english : display;
        }
        String labValue = renderLabValue(arg, locale);
        if (labValue != null) {
            return labValue;
        }
        String day = renderDate(arg, locale);
        return day != null ? day : arg;
    }

    /** The arguments as stored: numbers and booleans as is, keys as {@code {"key"}}, anything else as text. */
    public static List<Object> storable(Object[] args) {
        if (args == null || args.length == 0) {
            return Collections.emptyList();
        }
        List<Object> out = new ArrayList<>(args.length);
        for (Object arg : args) {
            out.add(storableArg(arg));
        }
        return out;
    }

    private static Object storableArg(Object arg) {
        if (arg == null) {
            return "";
        }
        if (arg instanceof Number || arg instanceof Boolean) {
            return arg;
        }
        if (arg instanceof LocalDate day) {
            return date(day);
        }
        if (arg instanceof Map<?, ?> map && map.get(DRUG_NAME_EN) instanceof String english
            && map.get(DRUG_NAME_DISPLAY) instanceof String display) {
            return Map.of(DRUG_NAME_EN, english, DRUG_NAME_DISPLAY, display);
        }
        if (arg instanceof Map<?, ?> map && map.get(DATE) instanceof String iso) {
            return Map.of(DATE, iso);
        }
        if (arg instanceof Map<?, ?> map && map.get(KEY) instanceof String k) {
            return map.get(ARGS) instanceof List<?> nested ? key(k, nested.toArray()) : key(k);
        }
        if (arg instanceof Map<?, ?> map && map.get(LAB_VALUE) instanceof String raw) {
            return labValue(raw, map.get(UNIT) instanceof String unit ? unit : null);
        }
        return String.valueOf(arg);
    }

    public String render(String messageKey, List<Object> args, Locale locale) {
        Object[] resolved = resolve(args, locale, 0);
        int durationIndex = switch (messageKey) {
            case "urgent.alert.unresolved", "urgent.alert.step.cover", "urgent.alert.step.lead",
                "urgent.alert.documenter.waiting" -> 3;
            case "urgent.alert.step.grouped", "urgent.alert.documenter.grouped",
                "urgent.alert.step.grouped.unresolved", "urgent.alert.documenter.grouped.unresolved",
                "pro.screening.unresolved" -> 2;
            case "urgent.alert.unresolved.admin" -> 0;
            default -> -1;
        };
        if (durationIndex < 0 || durationIndex >= resolved.length
            || !(resolved[durationIndex] instanceof Number minutes) || minutes.longValue() < 60) {
            return format(messageKey, resolved, locale);
        }
        // Render only the duration placeholder through a marker. Never scan or rewrite clinical free text.
        String marker = "__HMS_DURATION_VALUE__";
        while (java.util.Arrays.toString(resolved).contains(marker)) marker += "_";
        Object recordedMinutes = resolved[durationIndex];
        resolved[durationIndex] = marker;
        String rendered = format(messageKey, resolved, locale);
        // Some Spanish resources deliberately retain their English fallback. Read the unit actually rendered.
        for (String unit : List.of(" minutes", " minutos")) {
            if (rendered.contains(marker + unit)) {
                return rendered.replace(marker + unit, DisplayDurations.minutes(minutes.longValue(), locale));
            }
        }
        resolved[durationIndex] = recordedMinutes;
        return format(messageKey, resolved, locale);
    }

    /** Sentence ends a typed text may carry: the template's own full stop after one is one too many. */
    private static final String SENTENCE_ENDS = ".!?…";

    /**
     * QA R116 RT2-L3: a template that closes a sentence on a typed argument (« Motif : {2}. ») doubled the
     * full stop of a reason that has its own (« …la règle réflexe.. »). Such an argument goes in through a
     * marker; where the template puts its full stop right after it, that full stop is dropped. The argument
     * itself is never rewritten.
     */
    private String format(String messageKey, Object[] args, Locale locale) {
        Object[] marked = args.clone();
        Map<String, String> markers = new java.util.LinkedHashMap<>();
        for (int i = 0; i < marked.length; i++) {
            if (marked[i] instanceof String text && !text.isEmpty()
                && SENTENCE_ENDS.indexOf(text.charAt(text.length() - 1)) >= 0) {
                String marker = "\u0000HMS_ARG_" + i + "\u0000";
                markers.put(marker, text);
                marked[i] = marker;
            }
        }
        String rendered = messageSource.getMessage(messageKey, marked, locale);
        if (markers.isEmpty() || rendered == null) {
            return rendered;
        }
        for (Map.Entry<String, String> marker : markers.entrySet()) {
            rendered = rendered.replace(marker.getKey() + ".", marker.getValue())
                .replace(marker.getKey(), marker.getValue());
        }
        return rendered;
    }

    /** Key arguments rendered in {@code locale}; nested ones at most two levels deep. */
    private Object[] resolve(List<?> args, Locale locale, int depth) {
        if (args == null) {
            return new Object[0];
        }
        return args.stream()
            .map(arg -> {
                if (arg instanceof Map<?, ?> map && map.get(KEY) instanceof String k) {
                    Object[] nested = depth < 2 && map.get(ARGS) instanceof List<?> list
                        ? resolve(list, locale, depth + 1) : null;
                    return messageSource.getMessage(k, nested, k, locale);
                }
                return renderValue(arg, locale);
            })
            .toArray();
    }

    /**
     * A copy of {@code notification} with its body in {@code locale}; the row
     * itself when it has no key or the key no longer renders (its stored text
     * is still right, only in French). Never mutates the possibly managed row.
     */
    public Notification localized(Notification notification, Locale locale) {
        if (notification == null || notification.getMessageKey() == null || locale == null) {
            return notification;
        }
        String body;
        try {
            body = render(notification.getMessageKey(), notification.getMessageArgs(), locale);
        } catch (RuntimeException ex) {
            log.warn("Notification {} kept its stored text: key {} did not render ({})",
                notification.getId(), notification.getMessageKey(), ex.getClass().getSimpleName());
            return notification;
        }
        return Notification.builder()
            .id(notification.getId())
            .message(body)
            .messageKey(notification.getMessageKey())
            .messageArgs(notification.getMessageArgs())
            .type(notification.getType())
            .createdAt(notification.getCreatedAt())
            .read(notification.isRead())
            .recipientUsername(notification.getRecipientUsername())
            .build();
    }
}
