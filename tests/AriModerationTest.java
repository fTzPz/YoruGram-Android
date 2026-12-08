package org.telegram.ui;

import java.util.Arrays;

import org.telegram.ui.AriModeration.Status;

public final class AriModerationTest {
    public static void main(String[] args) {
        expect("РЕКЛАМА и Спам", "  спам\r\nреклама\nРЕКЛАМА\r  спам\n", false,
                Status.CHECKED, false, "спам", "реклама");
        expect("CAFE\u0301", "café", false, Status.CHECKED, false, "café");
        expect("breakfast", "FAST", false, Status.CHECKED, false, "fast");
        expect("обычное сообщение", "реклама", false, Status.CHECKED, false);
        expect("https://t.me/+token_1", "", true, Status.CHECKED, true);
        expect("(t.me/+token_1)", "", true, Status.CHECKED, true);
        expect("\"https://t.me/+token_1\"", "", true, Status.CHECKED, true);
        expect("'t.me/+token_1'", "", true, Status.CHECKED, true);
        expect("«t.me/+token_1»", "", true, Status.CHECKED, true);
        expect("“tg://join?invite=token”", "", true, Status.CHECKED, true);
        expect("‘t.me/+token_1’", "", true, Status.CHECKED, true);
        expect("{t.me/+token_1}", "", true, Status.CHECKED, true);
        expect("<https://t.me/+token_1>", "", true, Status.CHECKED, true);
        expect("[HTTPS://Telegram.Me/JOINCHAT/Ab-c_0]", "", true, Status.CHECKED, true);
        expect("join\u00a0tg://join?invite=token", "", true, Status.CHECKED, true);
        expect("https://t.me/channel", "", true, Status.CHECKED, false);
        expect("https://t.me.example/+token", "", true, Status.CHECKED, false);
        expect("https://example.com/t.me/+token", "", true, Status.CHECKED, false);
        expect("user@t.me/+token", "", true, Status.CHECKED, false);
        expect("https://not-t.me/+token", "", true, Status.CHECKED, false);
        expect("https://t.me/+", "", true, Status.CHECKED, false);
        expect("https://t.me/+12025550180", "", true, Status.CHECKED, false);
        expect("(t.me/+12025550180?text=hello&profile)", "", true, Status.CHECKED, false);
        expect("https://t.me/+12025550180 https://t.me/+123_token", "", true, Status.CHECKED, true);
        expect("https://t.me/joinchat/12345", "", true, Status.CHECKED, true);
        expect("tg://join?invite=12345", "", true, Status.CHECKED, true);
        expect("https://t.me/+token", "token", false, Status.CHECKED, false, "token");
        expect("text", "\n\u00a0\n", false, Status.NO_RULES, false);
        expect("\u00a0 \n", "rule", true, Status.INVALID_TEXT, false);
        expect("x".repeat(4001), "x", false, Status.INVALID_TEXT, false);
        expect("x", "x".repeat(1001), true, Status.INVALID_RULES, false);
        expect("x".repeat(4000), "x".repeat(1000), false,
                Status.CHECKED, false, "x".repeat(1000));
        expect("рек\u200Bлама", "реклама", false, Status.CHECKED, false, "реклама");
        expect("s\u00ADp\u2060a\uFEFFm", "spam", false, Status.CHECKED, false, "spam");
        expect("SPAM", "s\u200Bpam", false, Status.CHECKED, false, "spam");
        expect("pay\u00a0\u2028\u0085a  fee", "pay a fee", false, Status.CHECKED, false, "pay a fee");
        expect("spam ads", "spam\u2028ads\u0085spam\u2029", false, Status.CHECKED, false, "spam", "ads");
        expect("\u200B\u2060\uFEFF\u00AD\u0085", "rule", true, Status.INVALID_TEXT, false);
        expect("text", "\u200B\u2060\uFEFF\u00AD", false, Status.NO_RULES, false);
        expect(null, "rule", true, Status.INVALID_TEXT, false);
        expect("text", null, true, Status.INVALID_RULES, false);
        expect("a\u200Db", "ab", false, Status.CHECKED, false);
        expect("t.me/+\u200Btoken", "", true, Status.CHECKED, false);
        System.out.println("43 offline moderation checks passed");
    }

    private static void expect(String text, String rules, boolean checkInvites,
                               Status status, boolean hasInvite, String... matches) {
        AriModeration.Result result = AriModeration.inspect(text, rules, checkInvites);
        if (result.status != status || result.hasInvite != hasInvite
                || !result.matches.equals(Arrays.asList(matches))) {
            throw new AssertionError("Unexpected moderation result for: " + text);
        }
    }
}
