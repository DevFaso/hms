package com.example.hms.i18n;

/** Identifies outbound message templates. Provider and recipient errors are displayed in the UI. */
public final class SmsTemplateKeys {
    private SmsTemplateKeys() { }

    public static boolean isOutbound(String key) {
        return key.equals("patient.account.phone.changed") || key.startsWith("sms.") && !key.startsWith("sms.provider.")
            && !key.startsWith("sms.recipient.") && !key.equals("sms.message.required");
    }
}
