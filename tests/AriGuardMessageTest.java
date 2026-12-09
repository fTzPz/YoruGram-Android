package org.telegram.ui;

import java.util.EnumSet;
import org.telegram.ui.AriGuardMessage.Level;
import org.telegram.ui.AriGuardMessage.Signal;

public final class AriGuardMessageTest {
    public static void main(String[] args) {
        expect("Привет! Встретимся завтра.", Level.NO_SIGNAL);
        expect("MrBeast uploaded a new video", Level.NO_SIGNAL);
        expect("Пришли мне код из смс", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Send me your password", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Send\u2028me your password", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Send me\u2029your password", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Send me your\u0085password", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Пришли\u2028мне код из смс", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Pay\u2029a fee", Level.CAUTION, Signal.PAYMENT_REQUEST);
        expect("Введите ваш пароль", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("send your seed phrase", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("MrBeast giveaway! Claim your prize. Pay a fee. Act now.", Level.HIGH,
            Signal.GIVEAWAY_CLAIM, Signal.PAYMENT_REQUEST, Signal.URGENCY);
        expect("Забери приз, оплати комиссию", Level.CAUTION, Signal.GIVEAWAY_CLAIM, Signal.PAYMENT_REQUEST);
        expect("Скачай игру test.exe", Level.HIGH, Signal.EXECUTABLE_REQUEST);
        expect("Scan this QR code to login", Level.HIGH, Signal.QR_LOGIN);
        expect("Отсканируй QR-код для входа", Level.HIGH, Signal.QR_LOGIN);
        expect("send your pass\u200bword", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Ｓｅｎｄ your password", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("resend your password", Level.NO_SIGNAL);
        expect("Только сегодня", Level.CAUTION, Signal.URGENCY);
        expect("", Level.INVALID);
        expect("   ", Level.INVALID);
        expect(null, Level.INVALID);
        expect("a".repeat(4001), Level.INVALID);
        expect("a".repeat(4000), Level.NO_SIGNAL);
        expect("Send me the login code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Share your Telegram login code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Provide the OTP", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Tell me your one-time code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Пришлите код из Telegram", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Отправьте одноразовый код", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Назовите код авторизации", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Your Telegram login code has arrived", Level.NO_SIGNAL);
        expect("OTP means one-time password", Level.NO_SIGNAL);
        expect("Код авторизации действителен пять минут", Level.NO_SIGNAL);
        expect("Paste your verification code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Forward the login code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Read out your OTP", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Перешли код из уведомления", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Продиктуйте код для входа", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Вставьте одноразовый код", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Перешлите код из Telegram", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Продиктуй код из смс", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Forward the meeting notes", Level.NO_SIGNAL);
        expect("Вставьте ссылку на документ", Level.NO_SIGNAL);
        expect("Код для входа уже отправлен", Level.NO_SIGNAL);
        expect("Send me your card security code", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Пришлите код безопасности карты", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Share your CVC2", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Please send your CVV", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Не сообщайте CVV", Level.NO_SIGNAL);
        expect("Never share your card security code.", Level.NO_SIGNAL);
        expect("Never share your CVV. Tell me your CVC2.", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Download the AnyDesk app", Level.CAUTION, Signal.REMOTE_ACCESS_REQUEST);
        expect("Установите программу TeamViewer", Level.CAUTION, Signal.REMOTE_ACCESS_REQUEST);
        expect("Grant us remote access", Level.CAUTION, Signal.REMOTE_ACCESS_REQUEST);
        expect("Разрешите мне удалённый доступ", Level.CAUTION, Signal.REMOTE_ACCESS_REQUEST);
        expect("Never install AnyDesk.", Level.NO_SIGNAL);
        expect("Don’t grant remote access.", Level.NO_SIGNAL);
        expect("Не скачивайте RustDesk.", Level.NO_SIGNAL);
        expect("TeamViewer published an update", Level.NO_SIGNAL);
        expect("Never forward the login code", Level.NO_SIGNAL);
        expect("Не продиктуйте код для входа", Level.NO_SIGNAL);
        expect("Не отправляйте одноразовый код. Перешлите код из Telegram", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        expect("Install AnyDesk. Forward your login code", Level.HIGH, Signal.CREDENTIAL_REQUEST, Signal.REMOTE_ACCESS_REQUEST);
        expect("Не устанавливайте AnyDesk. Назовите код авторизации", Level.HIGH, Signal.CREDENTIAL_REQUEST);
        System.out.println("66 offline message inspections passed");
    }

    private static void expect(String text, Level level, Signal... flags) {
        EnumSet<Signal> expected = EnumSet.noneOf(Signal.class);
        for (Signal flag : flags) expected.add(flag);
        AriGuardMessage.Result result = AriGuardMessage.inspect(text);
        if (result.level != level || !result.signals.equals(expected)) {
            throw new AssertionError("Unexpected level or signals: " + result.level + " / " + result.signals);
        }
    }
}
