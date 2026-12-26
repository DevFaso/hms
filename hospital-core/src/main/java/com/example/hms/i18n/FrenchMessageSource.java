package com.example.hms.i18n;

import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.text.FieldPosition;
import java.text.Format;
import java.text.MessageFormat;
import java.text.ParsePosition;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Every French bundle consumer (including notifications and PDFs) uses the same name grammar. */
public class FrenchMessageSource extends ReloadableResourceBundleMessageSource {
    private static final Pattern PREFIX = Pattern.compile(
        "(?<![\\p{L}\\p{N}_])(auprès de|de|à)\\s+$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SIMPLE_ARGUMENT = Pattern.compile("\\{[0-9]+}");
    private static final Pattern FORMAT_TOKEN = Pattern.compile("'(?:''|[^'])*(?:'|$)|[{}]");
    private final ThreadLocal<Object[]> formattingArguments = new ThreadLocal<>();

    @Override
    protected String getMessageInternal(String code, Object[] args, Locale locale) {
        Object[] previous = formattingArguments.get();
        formattingArguments.set(args);
        try {
            return super.getMessageInternal(code, args, locale);
        } finally {
            if (previous == null) formattingArguments.remove();
            else formattingArguments.set(previous);
        }
    }

    @Override
    protected MessageFormat resolveCode(String code, Locale locale) {
        MessageFormat original = super.resolveCode(code, locale);
        Object[] args = formattingArguments.get();
        if (original == null || !locale.getLanguage().equals("fr") || args == null) return original;
        return withNameGrammar(code, original, locale, args);
    }

    private MessageFormat withNameGrammar(String code, MessageFormat original, Locale locale, Object[] args) {
        String message = original.toPattern();
        StringBuilder pattern = new StringBuilder();
        List<Replacement> replacements = new ArrayList<>();
        int copied = 0;
        for (Argument argument : topLevelArguments(message)) {
            if (!SIMPLE_ARGUMENT.matcher(argument.token()).matches()) continue;
            int argumentIndex = Integer.parseInt(argument.token().substring(1, argument.token().length() - 1));
            // MessageFormat does not invoke a Format for null or missing arguments.
            if (argumentIndex >= args.length || args[argumentIndex] == null) continue;
            var prefix = PREFIX.matcher(message.substring(copied, argument.start()));
            if (prefix.find()) {
                pattern.append(message, copied, copied + prefix.start());
                pattern.append(argument.token());
                replacements.add(new Replacement(argument.element(), prefix.group(1), isPlace(code, argumentIndex)));
                copied = argument.end();
            }
        }
        if (replacements.isEmpty()) return original;
        pattern.append(message, copied, message.length());
        MessageFormat result = super.createMessageFormat(pattern.toString(), locale);
        for (Replacement replacement : replacements) {
            result.setFormat(replacement.element(), new NameFormat(replacement, locale, SmsTemplateKeys.isOutbound(code)));
        }
        return result;
    }

    private static List<Argument> topLevelArguments(String message) {
        List<Argument> arguments = new ArrayList<>();
        var tokens = FORMAT_TOKEN.matcher(message);
        int depth = 0;
        int start = -1;
        while (tokens.find()) {
            if (tokens.group().charAt(0) == '\'') continue;
            if (tokens.group().equals("{")) {
                if (depth++ == 0) start = tokens.start();
            } else if (depth > 0 && --depth == 0) {
                arguments.add(new Argument(arguments.size(), start, tokens.end(), message.substring(start, tokens.end())));
            }
        }
        return arguments;
    }

    private record Argument(int element, int start, int end, String token) { }
    // Positional bundle arguments have no names. Mark only documented place slots.
    private static boolean isPlace(String code, int index) {
        return index == switch (code) {
            case "sms.pharmacy.dispensed", "sms.pharmacy.readyForCollection", "sms.pharmacy.readyReminder",
                "sms.pharmacy.readyCancelled", "sms.activation.staff" -> 1;
            case "sms.activation.registrar", "sms.activation.registrar.notSent",
                "sms.activation.registrar.unconfirmed", "sms.activation.registrar.byEmail", "sms.appointment.reminder", "sms.appointment.confirmation",
                "sms.waitlist.offer", "email.patient.appointmentReminder.body" -> 2;
            case "breakGlass.patient.optOutOverridden", "registration.patient.linkedByOtherOrganisation",
                "sms.recall.due", "sms.activation.patient",
                "sms.pharmacy.outOfStock.partner", "email.patient.resultAvailable.body",
                "labor.transfer.notice.in", "labor.transfer.notice.leftWithoutHandover" -> 0;
            default -> -1;
        };
    }

    private record Replacement(int element, String preposition, boolean place) { }

    private static final class NameFormat extends Format {
        private static final long serialVersionUID = 1L;
        private final Replacement replacement;
        private final char apostrophe;
        private final MessageFormat plain;

        private NameFormat(Replacement replacement, Locale locale, boolean sms) {
            this.replacement = replacement;
            this.apostrophe = sms ? '\'' : '’';
            this.plain = new MessageFormat("{0}", locale);
        }

        @Override
        public StringBuffer format(Object value, StringBuffer target, FieldPosition position) {
            String displayed = plain.format(new Object[]{value});
            return target.append(FrenchPhrase.format(displayed, replacement.preposition(), replacement.place(), apostrophe));
        }

        @Override
        public Object parseObject(String source, ParsePosition position) {
            // MessageSource only formats; do not pretend a contracted name is reversible.
            position.setErrorIndex(position.getIndex());
            return null;
        }
    }
}
