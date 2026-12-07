package com.example.hms.architecture;

import com.example.hms.i18n.SmsTemplateKeys;
import com.example.hms.service.integration.SmsTextNormalizer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D5800 class guard. An SMS body leaves the platform in a 7-bit alphabet, and a
 * character outside it reaches the phone as « ? ». Two guarantees:
 * every {@code sms.*} message, in every backend locale, comes out of the
 * normaliser as the conservative GSM-7 subset without a '?' the text did not
 * already have; and every class that hands a body to an SMS provider
 * normalises it first.
 */
@DisplayName("SMS texts are pure GSM-7 and every send path normalises")
class SmsGsm7GuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path BUNDLES = Paths.get("src/main/resources/i18n");
    private static final String[] LOCALES = {"", "_en", "_fr", "_es"};
    private static final Pattern PROVIDER_SEND =
        Pattern.compile("\\b(?:SmsDispatch|String)\\s+sendSms\\s*\\([^)]*\\)\\s*\\{");

    @Test
    @DisplayName("every sms.* key of every backend locale normalises to pure GSM-7")
    void everySmsTextNormalisesToGsm7() throws IOException {
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String locale : LOCALES) {
            Properties bundle = new Properties();
            try (Reader in = Files.newBufferedReader(
                BUNDLES.resolve("messages-notification" + locale + ".properties"), StandardCharsets.UTF_8)) {
                bundle.load(in);
            }
            for (String key : bundle.stringPropertyNames()) {
                if (!key.startsWith("sms.")) {
                    continue;
                }
                checked++;
                String raw = bundle.getProperty(key);
                String sent = SmsTextNormalizer.normalize(raw);
                if (!SmsTextNormalizer.isGsm7(sent)) {
                    problems.add(locale + " " + key + ": not GSM-7 after normalising");
                }
                if (!sent.codePoints().allMatch(c -> c < 0x80 || SmsTextNormalizer.PROVEN_ACCENTED.indexOf(c) >= 0)) {
                    problems.add(locale + " " + key + ": outside the proven subset");
                }
                if (count(sent, '?') != count(raw, '?')) {
                    problems.add(locale + " " + key + ": a character fell to '?'; map it in SmsTextNormalizer");
                }
            }
        }
        assertThat(checked).as("sms.* keys scanned").isGreaterThan(100);
        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("every class that sends through an SMS provider normalises the text first")
    void everyProviderSendNormalises() throws IOException {
        List<String> missing = new ArrayList<>();
        int senders = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = PROVIDER_SEND.matcher(source);
                if (m.find() && !source.contains("public interface ")) {
                    senders++;
                    if (!source.contains("SmsTextNormalizer.normalize(")) {
                        missing.add(file.getFileName().toString());
                    }
                }
            }
        }
        assertThat(senders).as("provider send implementations found").isGreaterThanOrEqualTo(3);
        assertThat(missing).as("provider sends that skip SmsTextNormalizer").isEmpty();
    }

    @Test
    void outboundTemplatesAreGsm7BeforeFormattingOrGatewayNormalization() throws IOException {
        String nonAscii = "£¥èéùìòÇØøÅåΔΦΓΛΩΠΨΣΘΞÆæßÉ¤¡ÄÖÑÜ§¿äöñüà€";
        try (Stream<Path> files = Files.list(BUNDLES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".properties")).toList()) {
                Properties bundle = new Properties();
                try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    bundle.load(in);
                }
                for (String key : bundle.stringPropertyNames()) {
                    if (SmsTemplateKeys.isOutbound(key)) {
                        assertThat(bundle.getProperty(key).codePoints().allMatch(c ->
                            c == '\n' || c == '\r' || (c >= 32 && c <= 126 && c != 96)
                            || nonAscii.indexOf(c) >= 0)).as("%s %s", file, key).isTrue();
                    }
                }
            }
        }
    }

    private static int count(String text, char c) {
        return (int) text.chars().filter(x -> x == c).count();
    }
}
