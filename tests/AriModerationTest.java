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
        expect("https://t.me/+token", "token", false, Status.CHECKED, false, "token");
        expect("text", "\n\u00a0\n", false, Status.NO_RULES, false);
        expect("\u00a0 \n", "rule", true, Status.INVALID_TEXT, false);
        expect("x".repeat(4001), "x", false, Status.INVALID_TEXT, false);
        expect("x", "x".repeat(1001), true, Status.INVALID_RULES, false);
        expect("x".repeat(4000), "x".repeat(1000), false,
                Status.CHECKED, false, "x".repeat(1000));
        System.out.println("27 offline moderation checks passed");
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
