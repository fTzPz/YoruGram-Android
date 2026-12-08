package app.arigram.vpn;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.security.NetworkSecurityPolicy;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;

/** User-triggered, local-only checks. Never reads account tokens or exports diagnostics. */
final class ShieldDiagnostics {
    private ShieldDiagnostics() { }

    @SuppressWarnings("deprecation")
    static String inspect(Context context) {
        StringBuilder text = new StringBuilder("Локальная проверка AriShield\n\n");
        ApplicationInfo app = context.getApplicationInfo();
        text.append("Сборка: ").append((app.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0 ? "проверочная, отладка разрешена" : "без Android-отладки").append('\n');
        text.append("Android backup: ").append((app.flags & ApplicationInfo.FLAG_ALLOW_BACKUP) == 0 ? "отключён" : "включён — проверь настройки").append('\n');
        text.append("Незащищённый HTTP: ").append(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted() ? "разрешён — проверь сборку" : "запрещён настройками приложения").append('\n');
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(),
                    Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES);
            Signature[] signatures = Build.VERSION.SDK_INT >= 28 ? info.signingInfo.getApkContentsSigners() : info.signatures;
            List<String> fingerprints = new ArrayList<>();
            if (signatures != null) for (Signature signature : signatures) fingerprints.add(VpnIntegrity.sha256(new ByteArrayInputStream(signature.toByteArray())));
            boolean configured = !BuildConfig.ARIVPN_EXPECTED_CERT_SHA256.isEmpty();
            text.append("Сертификат: ").append(!configured ? "эталон выпуска не задан" : VpnIntegrity.trustedSigner(BuildConfig.ARIVPN_EXPECTED_CERT_SHA256, fingerprints)
                    ? "совпадает с закреплённым сертификатом этой сборки" : "НЕ СОВПАДАЕТ с закреплённым сертификатом").append('\n');
            for (String fingerprint : fingerprints) text.append("SHA-256 сертификата: ").append(fingerprint).append('\n');
        } catch (Exception e) { text.append("Сертификат: не удалось проверить\n"); }
        try {
            boolean hardware = VpnSubscriptionStore.probe(context);
            text.append("Android Keystore: запись, чтение и AES-GCM прошли; ")
                    .append(hardware ? "ключ сообщает аппаратную защиту" : "аппаратная защита не подтверждена").append('\n');
        } catch (Exception e) { text.append("Android Keystore: проверка не пройдена; не сохраняй новые секреты до устранения ошибки\n"); }
        try (FileInputStream input = new FileInputStream(app.sourceDir)) {
            text.append("SHA-256 установленного APK: ").append(VpnIntegrity.sha256(input)).append('\n');
        } catch (Exception e) { text.append("Хеш APK: не удалось прочитать файл\n"); }
        text.append("\nСравни хеш APK с manifest полученного выпуска. Проверка сертификата не доказывает безопасность ОС и не является антивирусом. "
                + "Токены и VPN-конфигурации не читаются этой проверкой и не отправляются в сеть.");
        return text.toString();
    }
}
