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
        return withNameGrammar(original, locale, args);
    }

    private MessageFormat withNameGrammar(MessageFormat original, Locale locale, Object[] args) {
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
                replacements.add(new Replacement(argument.element(), prefix.group(1)));
                copied = argument.end();
            }
        }
        if (replacements.isEmpty()) return original;
        pattern.append(message, copied, message.length());
        MessageFormat result = super.createMessageFormat(pattern.toString(), locale);
        for (Replacement replacement : replacements) {
            result.setFormat(replacement.element(), new NameFormat(replacement.preposition(), locale));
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
    private record Replacement(int element, String preposition) { }

    private static final class NameFormat extends Format {
        private static final long serialVersionUID = 1L;
        private final String preposition;
        private final MessageFormat plain;

        private NameFormat(String preposition, Locale locale) {
            this.preposition = preposition;
            this.plain = new MessageFormat("{0}", locale);
        }

        @Override
        public StringBuffer format(Object value, StringBuffer target, FieldPosition position) {
            String displayed = plain.format(new Object[]{value});
            return target.append(FrenchPhrase.format(displayed, preposition));
        }

        @Override
        public Object parseObject(String source, ParsePosition position) {
            // MessageSource only formats; do not pretend a contracted name is reversible.
            position.setErrorIndex(position.getIndex());
            return null;
        }
    }
}
