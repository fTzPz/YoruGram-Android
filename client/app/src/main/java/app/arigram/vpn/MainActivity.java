package app.arigram.vpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.HashSet;
import android.content.pm.ResolveInfo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Original AriGram-style standalone UI. Launcher intents never import or start a tunnel. */
public final class MainActivity extends Activity {
    private static final int FILE_SUBSCRIPTION = 100, FILE_WIREGUARD = 101, VPN_PERMISSION = 102;
    private static final int VIOLET = 0xff8955e8;
    private int INK = 0xff251d38, MUTED = 0xff716a80, PALE = 0xfff4f2fa, SURFACE = Color.WHITE, ROW = 0xfffaf9fc, SELECTED = 0xfff1eaff, BUTTON = 0xfff2edf9;
    private VpnRuntime runtime;
    private NativeCloudState cloud;
    private NativeCloudDialog cloudDialog;
    private final Runnable cloudListener = () -> { if (runtime != null) runtime.ui.post(this::render); };
    private ScrollView scroll;
    private LinearLayout content;
    private boolean useReality = true, useAccount, awaitingPermission, permissionForReality, permissionForAccount;
    private static final int PAGE_VPN = 0, PAGE_SUBSCRIPTIONS = 1, PAGE_PROFILE = 2;
    private int page = PAGE_VPN;
    private boolean renderedExpired;
    private final Runnable renderListener = this::render;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            runtime.refreshStats();
            VpnSubscription subscription = useAccount ? runtime.account.catalog : runtime.subscriptions.subscription();
            boolean expired = subscription != null && subscription.isExpired(System.currentTimeMillis() / 1000);
            if (expired != renderedExpired) render();
            runtime.ui.postDelayed(this, 3000);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        runtime = VpnRuntime.get(this);
        cloud = NativeCloudDialog.state(this);
        if (saved != null) {
            int restoredPage = saved.getInt("orbit_page", PAGE_VPN);
            page = restoredPage >= PAGE_VPN && restoredPage <= PAGE_PROFILE ? restoredPage : PAGE_VPN;
            useReality = saved.getBoolean("reality", true);
            useAccount = saved.getBoolean("vpn_account", false);
            awaitingPermission = saved.getBoolean("permission", false);
            permissionForReality = saved.getBoolean("permission_reality", true);
            permissionForAccount = saved.getBoolean("permission_account", false);
        } else if (runtime.up) useReality = false;
        else useAccount = runtime.reality.accountTunnel;
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.setBackgroundColor(PALE);
        content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(16), dp(20), dp(28));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(scroll);
        render();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("orbit_page", page);
        out.putBoolean("reality", useReality); out.putBoolean("permission", awaitingPermission);
        out.putBoolean("vpn_account", useAccount); out.putBoolean("permission_account", permissionForAccount);
        out.putBoolean("permission_reality", permissionForReality);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume(); runtime.observer = renderListener;
        cloud.addListener(cloudListener);
        if (runtime.auto != null) runtime.auto.resumeFromUser();
        render();
        runtime.ui.removeCallbacks(tick); tick.run();
    }

    @Override protected void onPause() {
        cloud.removeListener(cloudListener);
        runtime.ui.removeCallbacks(tick);
        if (runtime.observer == renderListener) runtime.observer = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (cloudDialog != null) { cloudDialog.dismiss(); cloudDialog = null; }
        super.onDestroy();
    }

    private void openCloud() {
        if (cloudDialog != null) cloudDialog.dismiss();
        cloudDialog = new NativeCloudDialog(this, cloud);
        cloudDialog.show();
    }

    private void closeAccount(boolean revoke) {
        // Cancel queued Cloud work at the user's intent, before auto/tunnel
        // shutdown can defer clearing the VPN account identity.
        cloud.revoke();
        runtime.closeAccount(revoke);
    }

    private boolean locked() { return runtime.up || runtime.busy || runtime.reality.active() || runtime.reality.busy() || runtime.routingBusy || runtime.wireGuardStorageBusy || runtime.pathHealthBusy || (runtime.smart != null && runtime.smart.model.enabled()) || (runtime.auto != null && (runtime.auto.model.enabled() || runtime.auto.model.busy())) || awaitingPermission; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void applyCloudTheme() {
        String theme = cloud.theme();
        boolean dark = theme.equals("dark") || theme.equals("amoled") || (theme.equals("system")
                && (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        INK = dark ? Color.WHITE : 0xff251d38;
        MUTED = dark ? 0xffa49ab5 : 0xff716a80;
        PALE = theme.equals("amoled") ? Color.BLACK : dark ? 0xff100d17 : 0xfff4f2fa;
        SURFACE = theme.equals("amoled") ? 0xff101014 : dark ? 0xff1b1428 : Color.WHITE;
        ROW = dark ? 0xff21182e : 0xfffaf9fc;
        SELECTED = dark ? 0xff352552 : 0xfff1eaff;
        BUTTON = dark ? 0xff2b2243 : 0xfff2edf9;
        scroll.setBackgroundColor(PALE);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    private void render() {
        if (content == null || isFinishing()) return;
        cloud.bind(runtime.account.cloudRequestAccess(), runtime.account.identityBinding(), !runtime.account.busy);
        applyCloudTheme();
        if (runtime.account.pairing != null) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        int scrollY = scroll.getScrollY();
        final int renderedPage = page;
        VpnSubscription current = useAccount ? runtime.account.catalog : runtime.subscriptions.subscription();
        renderedExpired = current != null && current.isExpired(System.currentTimeMillis() / 1000);
        content.removeAllViews();
        TextView heading = text(content, "AriVPN", 30, INK, true);
        heading.setPadding(0, dp(4), 0, 0);
        space(content, 14);
        renderNavigation();
        space(content, 14);
        if (page == PAGE_SUBSCRIPTIONS) {
            renderCompactDisconnect();
            renderSubscriptions();
            restoreScroll(renderedPage, scrollY);
            return;
        }
        if (page == PAGE_PROFILE) {
            renderCompactDisconnect();
            renderProfile();
            restoreScroll(renderedPage, scrollY);
            return;
        }
        LinearLayout hero = panel(content, true);
        text(hero, "ТВОЁ ПОДКЛЮЧЕНИЕ", 11, 0xffeee5ff, true);
        String state;
        if (runtime.up) state = runtime.wireGuardHealth != null && runtime.wireGuardHealth.state == VpnPathHealth.State.VERIFIED
                ? "HTTPS через WireGuard проверен" : runtime.wireGuardHealth != null && runtime.wireGuardHealth.state == VpnPathHealth.State.DEGRADED
                ? "HTTPS через WireGuard не подтверждён" : "WireGuard · связь не проверена";
        else if (runtime.reality.state.equals("HTTPS_VERIFIED")) state = "HTTPS через VPN проверен";
        else if (runtime.reality.state.equals("DEGRADED")) state = "HTTPS через VPN не подтверждён";
        else if (runtime.reality.active()) state = "VPN-интерфейс · проверяем связь";
        else if (locked()) state = "Выполняется…";
        else state = "Не подключено";
        TextView stateText = text(hero, state, 24, Color.WHITE, true);
        stateText.setPadding(0, dp(12), 0, dp(8));
        String detail;
        if (runtime.up) {
            detail = runtime.freshPeers >= 0 ? "Свежие рукопожатия: " + runtime.freshPeers + " из " + runtime.profile.getPeers().size()
                    : "Статистика рукопожатий пока недоступна";
            if (runtime.wireGuardHealth != null && runtime.wireGuardHealth.state == VpnPathHealth.State.VERIFIED)
                detail += "\nПолный HTTPS-обмен: " + runtime.wireGuardHealth.latencyMillis + " мс · " + runtime.wireGuardProbeOrigin;
            else if (runtime.wireGuardProbeOrigin.isEmpty()) detail += "\nДоверенный адрес HTTPS-проверки не задан.";
            detail += "\nПроверка через VPN Network каждые 30 с. Это не скорость и не подтверждение exit IP.";
        } else if (runtime.reality.active()) {
            detail = runtime.reality.node + (runtime.reality.state.equals("HTTPS_VERIFIED")
                    ? "\nПолный HTTPS-обмен с сервером подписки: " + runtime.reality.latencyMillis + " мс. Проверка каждые 30 с."
                    : "\nПередача данных ещё не подтверждена HTTPS-проверкой.");
        } else if (useReality) {
            VpnSubscription.Node node = useAccount ? runtime.account.selected() : runtime.subscriptions.selected();
            if (node != null) detail = "Выбран: " + node.name + " · VLESS / REALITY";
            else detail = useAccount ? "Войди через кабинет AriGram и дождись готовности узлов."
                    : "Добавь подписку AriVPN и выбери сервер.";
        } else detail = runtime.profile == null ? "Добавь клиентский файл WireGuard." : "Профиль WireGuard готов к подключению.";
        text(hero, detail, 13, 0xffeee5ff, false);
        space(hero, 16);
        boolean active = runtime.up || runtime.reality.active();
        boolean canConnect = canConnectSelected();
        button(hero, active ? "Отключить" : "Подключить", () -> toggleConnection(),
                active || (!locked() && canConnect), true);

        if (!runtime.reality.error.isEmpty()) warning(content, error(runtime.reality.error));
        if (runtime.wireGuardError != null) warning(content, runtime.wireGuardError);
        if (runtime.routingError != null) warning(content, runtime.routingError);
        if (runtime.subscriptionStorageError != null) warning(content, runtime.subscriptionStorageError);
        space(content, 16);
        LinearLayout quick = panel(content, false);
        text(quick, "Текущий профиль", 17, INK, true);
        VpnSubscription.Node selected = useAccount ? runtime.account.selected() : runtime.subscriptions.selected();
        if (!useReality) {
            text(quick, runtime.profile == null ? "WireGuard не настроен" : "WireGuard · профиль загружен", 14, MUTED, false);
        } else {
            text(quick, selected == null ? "Сервер не выбран" : selected.name, 16, INK, true);
            text(quick, useAccount ? "Аккаунт AriGram" : "Импортированная подписка", 12, MUTED, false);
        }
        if (current != null) {
            text(quick, current.expiresAt == 0 ? "Срок ссылки не указан" : renderedExpired
                    ? "Срок ссылки истёк" : "VPN-ссылка действует до " + date(current.expiresAt), 13, MUTED, false);
        }
        boolean canManage = !locked() && !runtime.subscriptionBusy();
        button(quick, runtime.subscriptions.subscription() == null && runtime.subscriptions.source() == null
                ? "＋ Добавить подписку" : "＋ Заменить подписку", this::chooseImport, canManage, false);
        button(quick, "Подписки и серверы", () -> switchPage(PAGE_SUBSCRIPTIONS), true, false);
        if (runtime.routing == null && !runtime.routingBusy) {
            text(quick, "Сначала настрой область VPN в профиле.", 13, MUTED, false);
            button(quick, "Настройки подключения", () -> switchPage(PAGE_PROFILE), true, false);
        }
        restoreScroll(renderedPage, scrollY);
    }

    private void restoreScroll(int renderedPage, int scrollY) {
        scroll.post(() -> { if (page == renderedPage) scroll.scrollTo(0, scrollY); });
    }

    private void switchPage(int target) {
        if (page == target) return;
        page = target;
        scroll.scrollTo(0, 0);
        render();
    }

    private void renderNavigation() {
        LinearLayout nav = new LinearLayout(this);
        content.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        navigationItem(nav, "VPN", PAGE_VPN);
        navigationItem(nav, "Подписки", PAGE_SUBSCRIPTIONS);
        navigationItem(nav, "Профиль", PAGE_PROFILE);
    }

    private void navigationItem(LinearLayout nav, String label, int target) {
        Button view = new Button(this);
        boolean selected = page == target;
        view.setText(label); view.setAllCaps(false); view.setTextSize(13);
        view.setTextColor(selected ? Color.WHITE : INK);
        view.setSelected(selected);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x338758f4),
                rounded(selected ? 0xff6945bb : BUTTON, 14), null));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
        params.setMargins(dp(2), 0, dp(2), 0);
        nav.addView(view, params);
        view.setOnClickListener(clicked -> switchPage(target));
    }

    private void renderCompactDisconnect() {
        if (runtime.up || runtime.reality.active()) {
            button(content, "Отключить VPN", this::toggleConnection, true, false);
        }
    }

    private void renderSubscriptions() {
        space(content, 18);
        LinearLayout managed = panel(content, false);
        text(managed, "Подписки и серверы", 19, INK, true);
        text(managed, "Импортируй ссылку AriGram, JSON или совместимый VLESS-профиль. Пока хранится одна импортированная подписка.", 13, MUTED, false);
        space(managed, 12);
        boolean canManage = !locked() && !runtime.subscriptionBusy();
        button(managed, runtime.subscriptions.subscription() == null && runtime.subscriptions.source() == null ? "Добавить подписку" : "Заменить подписку", this::chooseImport, canManage, false);
        VpnSubscription subscription = runtime.subscriptions.subscription();
        VpnSubscriptionSource source = runtime.subscriptions.source();
        if (runtime.subscriptionBusy()) text(managed, "Обрабатываем подписку…", 13, VIOLET, false);
        if (runtime.subscriptionStorageError != null) warning(managed, runtime.subscriptionStorageError);
        if (runtime.subscriptions.error() != null) {
            warning(managed, error(runtime.subscriptions.error().name())
                    + (subscription == null ? "" : " Предыдущий список сохранён."));
        }
        if (source != null) {
            text(managed, "Источник: " + source.origin, 12, MUTED, false);
            if (subscription == null || runtime.subscriptions.accessBlocked()) {
                text(managed, "Перед подключением обнови серверы, чтобы подтвердить доступ.", 12, MUTED, false);
            }
            button(managed, "Обновить серверы", () -> runtime.importSubscription(source::fetch, source), canManage, false);
        }
        if (subscription != null) {
            space(managed, 14);
            text(managed, subscription.title, 16, INK, true);
            if (source == null) text(managed, "Источник: импортированный файл или профиль", 12, MUTED, false);
            String expiry = subscription.expiresAt == 0 ? "Срок не указан в VLESS-профиле."
                    : (subscription.isExpired(System.currentTimeMillis() / 1000) ? "Срок VPN-ссылки истёк: " : "VPN-ссылка действует до ") + date(subscription.expiresAt);
            text(managed, expiry + "\nСрок VPN-ссылки считается отдельно от Premium.", 12, MUTED, false);
            text(managed, "Обновлено: " + date(runtime.subscriptions.updatedAt()), 12, MUTED, false);
            space(managed, 8);
            text(managed, "Серверы · " + subscription.nodes.size(), 16, INK, true);
            button(managed, getString(R.string.vpn_server_search_title), () -> showServerSearch(subscription, false),
                    canManage, false);
            for (VpnSubscription.Node node : subscription.nodes) {
                boolean selected = runtime.subscriptions.selected() != null && node.id.equals(runtime.subscriptions.selected().id);
                LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                GradientDrawable background = rounded(selected ? SELECTED : ROW, 14);
                if (selected) background.setStroke(dp(1), VIOLET);
                row.setBackground(background);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(8);
                managed.addView(row, params);
                text(row, (selected ? "●  " : "○  ") + node.name, 15, selected ? VIOLET : INK, true);
                text(row, (node.country.equals("--") ? "" : node.country + " · ") + "VLESS / REALITY"
                        + (node.tier.equals("UNKNOWN") ? "" : " · " + node.tier), 12, MUTED, false);
                row.setEnabled(canManage);
                row.setOnClickListener(view -> { useReality = true; useAccount = false; runtime.selectSubscription(node.id); render(); });
            }
        }
        if (subscription != null || source != null || runtime.savedSubscriptionUnreadable) {
            button(managed, "Удалить подписку", () -> new AlertDialog.Builder(this)
                    .setTitle("Удалить подписку?").setMessage("Приложение удалит подписку с этого устройства. Управлять серверным доступом можно в кабинете.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, which) -> runtime.forgetSubscription()).show(),
                    canManage, false);
        }
        if (source != null) button(managed, "Открыть кабинет AriGram", () -> openAccount(source.origin), true, false);


        if (runtime.account.catalog != null) {
            button(content, "Серверы аккаунта AriGram", () -> switchPage(PAGE_PROFILE), true, false);
        }
    }

    private void renderProfile() {
        space(content, 18);
        LinearLayout modes = new LinearLayout(this);
        content.addView(modes);
        mode(modes, "Аккаунт", true, true);
        mode(modes, "Ссылка", true, false);
        mode(modes, "WireGuard", false, false);
        if (!runtime.reality.error.isEmpty()) warning(content, error(runtime.reality.error));
        if (runtime.wireGuardError != null) warning(content, runtime.wireGuardError);

        if (runtime.smart != null) renderSmartConnect();
        renderRouting();
        if (runtime.auto != null) renderAutoConnect();
        renderAccount();
        button(content, "AriGram Cloud · тема и избранное", this::openCloud, true, false);

        space(content, 16);
        LinearLayout wireguard = panel(content, false);
        text(wireguard, "Свой профиль WireGuard", 18, INK, true);
        text(wireguard, runtime.profile == null ? "Файл .conf от разрешённого сервера."
                : "Профиль загружен · пиров: " + runtime.profile.getPeers().size(), 13, MUTED, false);
        button(wireguard, "Импортировать WireGuard", () -> openFile(FILE_WIREGUARD), !locked(), false);
        if (runtime.profile != null || runtime.savedWireGuardUnreadable) button(wireguard, "Удалить профиль WireGuard", () -> new AlertDialog.Builder(this)
                .setTitle("Удалить WireGuard?").setMessage("Зашифрованный профиль и локальный ключ хранения будут удалены. Серверный peer отзывается у владельца узла.")
                .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, which) -> runtime.forgetWireGuard()).show(), !locked(), false);
        text(wireguard, runtime.wireGuardProbeOrigin.isEmpty() ? "HTTPS-проверка: адрес не задан; интерфейс и рукопожатия не подтверждают передачу данных."
                : "Адрес проверки: " + runtime.wireGuardProbeOrigin + "/health", 12, MUTED, false);
        button(wireguard, "Настроить HTTPS-проверку", this::chooseProbeOrigin, !locked(), false);
        text(wireguard, "WireGuard применяет маршруты профиля к выбранной выше области приложений. Перед сменой протокола отключи текущий туннель.", 12, MUTED, false);
        space(content, 20);
        text(content, "Подписка, правила приложений и WireGuard сохраняются зашифрованно под отдельными ключами. После перезапуска VPN включается только по твоей команде.", 12, MUTED, false);
        space(content, 8);
        text(content, "AriVPN " + getResources().getString(R.string.arivpn_version) + " · экспериментальная Android-сборка\nЯдро Xray 26.11.9 · WireGuard\nПроверка HTTPS не является тестом скорости, SLA или гарантией отсутствия утечек.", 11, MUTED, false);
        button(content, "Лицензии и исходники компонентов", this::showLicenses, true, false);
        button(content, runtime.shieldBusy ? "AriShield: проверяем…" : "AriShield · проверить эту установку", runtime::inspectSecurity, !runtime.shieldBusy, false);
        if (runtime.shieldReport != null) {
            TextView report = text(content, runtime.shieldReport, 12, MUTED, false);
            report.setTextIsSelectable(true);
        }
    }

    private void renderRouting() {
        space(content, 16);
        LinearLayout panel = panel(content, false);
        text(panel, "Какие приложения используют VPN", 17, INK, true);
        VpnRoutingPolicy policy = runtime.routing;
        String label = policy == null ? "Нужно выбрать область VPN" : policy.mode == VpnRoutingPolicy.Mode.ALL ? "Все приложения"
                : (policy.mode == VpnRoutingPolicy.Mode.INCLUDE ? "Только выбранные: " : "Все, кроме выбранных: ") + policy.packages.size();
        text(panel, label, 13, MUTED, false);
        if (runtime.routingError != null) warning(panel, runtime.routingError);
        button(panel, "Изменить область VPN", this::chooseRouting, !locked(), false);
        text(panel, "Вне выбранной области трафик идёт напрямую. AriVPN остаётся внутри VPN для проверки HTTPS. Правила применяются при следующем подключении.", 12, MUTED, false);
        if (runtime.auto == null) text(panel, "Постоянный VPN и блокировка трафика при отключении пока не доступны в этой сборке. После остановки туннеля обычная сеть восстанавливается.", 12, MUTED, false);
    }

    private void chooseRouting() {
        new AlertDialog.Builder(this).setTitle("Область VPN")
                .setItems(new String[]{"Все приложения", "Только выбранные приложения", "Все, кроме выбранных"}, (dialog, which) -> {
                    if (which == 0) runtime.setRouting(VpnRoutingPolicy.all());
                    else chooseRoutingApps(which == 1 ? VpnRoutingPolicy.Mode.INCLUDE : VpnRoutingPolicy.Mode.EXCLUDE);
                }).setNegativeButton("Отмена", null).show();
    }

    @SuppressWarnings("deprecation")
    private void chooseRoutingApps(VpnRoutingPolicy.Mode mode) {
        TreeMap<String, String> labels = new TreeMap<>();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo item : getPackageManager().queryIntentActivities(launcher, 0)) {
            if (item.activityInfo == null || item.activityInfo.packageName.equals(getPackageName())) continue;
            String name = item.activityInfo.packageName;
            labels.put(name, item.loadLabel(getPackageManager()).toString() + "\n" + name);
        }
        VpnRoutingPolicy previous = runtime.routing;
        HashSet<String> selected = new HashSet<>();
        if (previous != null && previous.mode == mode) selected.addAll(previous.packages);
        for (String name : selected) labels.putIfAbsent(name, name + " (приложение недоступно)");
        List<String> names = new ArrayList<>(labels.keySet());
        if (names.isEmpty()) { toast("Доступных приложений нет. Установи нужное приложение и повтори выбор."); return; }
        String[] displayed = new String[names.size()];
        boolean[] checked = new boolean[names.size()];
        for (int i = 0; i < names.size(); i++) { displayed[i] = labels.get(names.get(i)); checked[i] = selected.contains(names.get(i)); }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(mode == VpnRoutingPolicy.Mode.INCLUDE ? "Используют VPN" : "Работают напрямую")
                .setMultiChoiceItems(displayed, checked, (view, which, value) -> {
                    if (value) selected.add(names.get(which)); else selected.remove(names.get(which));
                }).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try { runtime.setRouting(VpnRoutingPolicy.of(mode, selected)); dialog.dismiss(); }
            catch (Exception e) { toast("Выбери от 1 до 100 приложений. Для всех приложений используй отдельный режим."); }
        }));
        dialog.show();
    }

    private void renderAutoConnect() {
        space(content, 16);
        LinearLayout panel = panel(content, false);
        text(panel, "Автоподключение · испытательный режим", 17, INK, true);
        VpnAutoConnect auto = runtime.auto.model;
        text(panel, auto.enabled() ? "Выбранный профиль сохранён для восстановления" : "Автоподключение выключено", 13, MUTED, false);
        if (auto.message != null) text(panel, auto.message, 12, MUTED, false);
        text(panel, "Эта отдельная сборка требует приёмки на Android. В настройках системы отдельно включаются постоянный VPN и «Блокировать соединения без VPN». Исключённые из VPN приложения при системной блокировке теряют интернет. Приложение само не включает lockdown и не подтверждает отсутствие утечек.", 12, MUTED, false);
        if (!auto.enabled()) button(panel, "Восстанавливать выбранное подключение", () -> {
            try {
                VpnAutoConnectPlan.Kind kind = !useReality ? VpnAutoConnectPlan.Kind.WIREGUARD
                        : useAccount ? VpnAutoConnectPlan.Kind.ACCOUNT : VpnAutoConnectPlan.Kind.SUBSCRIPTION;
                VpnSubscription.Node selected = useAccount ? runtime.account.selected() : runtime.subscriptions.selected();
                runtime.auto.enable(kind, kind == VpnAutoConnectPlan.Kind.WIREGUARD ? "" : selected.id);
            } catch (Exception e) { toast("Сначала подключи выбранный профиль вручную и подтверди разрешение Android, затем отключи его и повтори настройку."); }
        }, !auto.busy() && !locked() && canConnectSelected(), false);
        if (auto.enabled() || auto.unreadable) button(panel, "Остановить и забыть автоподключение", () -> auto.stop(null), true, false);
        button(panel, "Настройки VPN Android", () -> {
            try { startActivity(new Intent(android.provider.Settings.ACTION_VPN_SETTINGS)); }
            catch (RuntimeException e) { toast("Открой VPN в настройках Android вручную."); }
        }, true, false);
    }

    private void renderAccount() {
        NativeVpnAccount account = runtime.account;
        space(content, 18);
        LinearLayout panel = panel(content, false);
        text(panel, "Вход через AriGram", 19, INK, true);
        if (account.message != null) text(panel, account.message, 13, MUTED, false);
        if (account.signingIn()) {
            VpnPairingClient.Pairing pairing = account.pairing;
            if (pairing != null) {
                text(panel, pairing.code, 24, VIOLET, true);
                text(panel, "Введи этот код в кабинете " + account.accountOrigin() + ".", 13, MUTED, false);
                button(panel, "Подтвердить в браузере", () -> openWebsite(pairing.verificationUrl), true, false);
            }
            button(panel, account.cancelling() ? "Повторить отзыв" : "Отменить вход", account::cancel,
                    !account.cancelling() || !account.busy, false);
        } else if (account.signedInOrigin() != null) {
            text(panel, account.signedInOrigin(), 13, MUTED, false);
            if (account.catalog != null) {
                text(panel, "Доступ до " + date(account.catalog.expiresAt), 13, MUTED, false);
                button(panel, getString(R.string.vpn_server_search_title), () -> showServerSearch(account.catalog, true),
                        !locked(), false);
                for (VpnSubscription.Node node : account.catalog.nodes) {
                    VpnSubscription.Node selected = account.selected();
                    String label = (selected != null && selected.id.equals(node.id) ? "●  " : "○  ") + (cloud.favorite(node.id) ? "★  " : "") + node.name;
                    button(panel, label, () -> {
                        useReality = true;
                        useAccount = true;
                        account.select(node.id);
                    }, !locked(), false);
                }
            }
            button(panel, "Обновить серверы аккаунта", account::refresh, !account.busy, false);
            button(panel, "Выйти и отозвать профиль", () -> new AlertDialog.Builder(this).setTitle("Выйти из AriVPN?")
                    .setMessage("AriVPN отключит подключение аккаунта и запросит отзыв VPN-профиля в кабинете.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Выйти", (dialog, which) -> closeAccount(true)).show(),
                    !account.busy, false);
        } else if (account.unreadable) {
            button(panel, "Удалить запись входа", () -> closeAccount(false), !account.busy, false);
        } else {
            button(panel, "Войти через кабинет", this::chooseAccountOrigin, !account.busy && !locked(), false);
        }
        if (account.pairing == null && account.accountOrigin() != null) {
            button(panel, "Открыть кабинет", () -> openAccount(account.accountOrigin()), true, false);
        }
    }

    private void showServerSearch(VpnSubscription subscription, boolean account) {
        if (subscription == null) return;
        LinearLayout dialogContent = new LinearLayout(this);
        dialogContent.setOrientation(LinearLayout.VERTICAL);
        dialogContent.setPadding(dp(20), 0, dp(20), 0);
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint(R.string.vpn_server_search_hint);
        dialogContent.addView(search);
        TextView empty = new TextView(this);
        empty.setText(R.string.vpn_server_search_empty);
        empty.setPadding(0, dp(12), 0, dp(12));
        dialogContent.addView(empty);
        ListView results = new ListView(this);
        int resultsHeight = Math.min(256, getResources().getConfiguration().screenHeightDp / 3);
        dialogContent.addView(results, new LinearLayout.LayoutParams(-1, dp(resultsHeight)));
        ArrayAdapter<String> labels = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        results.setAdapter(labels);
        List<VpnSubscription.Node> matches = new ArrayList<>();
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            matches.clear();
            labels.setNotifyOnChange(false);
            labels.clear();
            for (VpnSubscription.Node node : subscription.nodes) {
                Locale country = Locale.forLanguageTag("und-" + node.country);
                String countryName = country.getDisplayCountry(locale);
                String display = countryName.isEmpty() ? node.name : node.name + " · " + countryName;
                if (display.toLowerCase(Locale.ROOT).contains(query)
                        || node.country.toLowerCase(Locale.ROOT).contains(query)
                        || country.getDisplayCountry(Locale.ENGLISH).toLowerCase(Locale.ROOT).contains(query)) {
                    matches.add(node);
                    labels.add(display);
                }
            }
            labels.notifyDataSetChanged();
            empty.setVisibility(matches.isEmpty() ? View.VISIBLE : View.GONE);
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) { filter.run(); }
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.vpn_server_search_title)
                .setView(dialogContent).setNegativeButton(android.R.string.cancel, null).create();
        results.setOnItemClickListener((parent, view, position, id) -> {
            VpnSubscription current = account ? runtime.account.catalog : runtime.subscriptions.subscription();
            if (current != subscription || locked() || (!account && runtime.subscriptionBusy())) {
                toast(getString(R.string.vpn_server_search_changed));
                dialog.dismiss();
                return;
            }
            useReality = true;
            useAccount = account;
            String nodeId = matches.get(position).id;
            if (account) runtime.account.select(nodeId);
            else runtime.selectSubscription(nodeId);
            dialog.dismiss();
            render();
        });
        filter.run();
        dialog.show();
    }

    private void renderSmartConnect() {
        LinearLayout panel = panel(content, false);
        text(panel, "Smart Connect · эксперимент", 18, INK, true);
        text(panel, "После двух неудачных HTTPS-проверок — до трёх других узлов текущей подписки с паузами 5, 10 и 20 с. Сначала свежие успешные замеры, затем непроверенные узлы. Скорость и exit IP не измеряются.", 12, MUTED, false);
        text(panel, "Нужны активный REALITY, доверенный адрес кабинета и системный Android lockdown. Режим действует только в этой сессии и не включается вместе с автоподключением.", 12, MUTED, false);
        if (runtime.smart.model.message != null) text(panel, runtime.smart.model.message, 12, MUTED, false);
        button(panel, runtime.smart.model.enabled() ? "Выключить Smart Connect" : "Включить Smart Connect", () -> {
            if (runtime.smart.model.enabled()) runtime.smart.model.stop();
            else if (!runtime.smart.enable()) Toast.makeText(this, "Проверь lockdown, HTTPS-соединение и наличие двух узлов подписки.", Toast.LENGTH_LONG).show();
        }, runtime.smart.model.enabled() || (runtime.reality.active() && runtime.reality.lockdown && !runtime.auto.model.enabled() && !runtime.auto.model.busy()), false);
        space(content, 16);
    }

    private void chooseProbeOrigin() {
        EditText input = new EditText(this);
        input.setSaveEnabled(false); input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://"); input.setText(runtime.wireGuardProbeOrigin);
        new AlertDialog.Builder(this).setTitle("Доверенный адрес HTTPS-проверки")
                .setMessage("Укажи свой кабинет с /health. Запрос идёт только через WireGuard, без токена аккаунта. Пустое поле отключает проверку.")
                .setView(input).setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", (dialog, which) -> runtime.setWireGuardProbeOrigin(input.getText().toString().trim())).show();
    }

    private void chooseAccountOrigin() {
        EditText input = new EditText(this);
        input.setSaveEnabled(false);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://");
        if (runtime.account.accountOrigin() != null) input.setText(runtime.account.accountOrigin());
        new AlertDialog.Builder(this).setTitle("Адрес кабинета AriGram").setView(input)
                .setNegativeButton("Отмена", null).setPositiveButton("Проверить", (dialog, which) -> {
                    try {
                        String origin = VpnPairingClient.origin(input.getText().toString().trim());
                        new AlertDialog.Builder(this).setTitle("Подтверди адрес кабинета")
                                .setMessage(origin + "\nПродолжай, если это доверенный кабинет AriGram.")
                                .setNegativeButton("Отмена", null).setPositiveButton("Запросить код", (confirm, action) -> {
                                    useReality = true;
                                    useAccount = true;
                                    runtime.account.start(origin);
                                }).show();
                    } catch (java.io.IOException e) { toast("Введи HTTPS-адрес кабинета без пути или параметров."); }
                }).show();
    }

    private void mode(LinearLayout row, String label, boolean reality, boolean account) {
        Button button = new Button(this); button.setText(label); button.setAllCaps(false);
        boolean selected = useReality == reality && (!reality || useAccount == account);
        button.setTextColor(selected ? Color.WHITE : VIOLET);
        button.setBackground(rounded(selected ? VIOLET : 0xffeae3f8, 14));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1); params.setMargins(dp(3), 0, dp(3), 0);
        row.addView(button, params); button.setEnabled(!locked()); button.setAlpha(locked() ? .6f : 1f);
        button.setOnClickListener(view -> { useReality = reality; useAccount = account; render(); });
    }

    private boolean canConnectSelected() {
        if (runtime.routing == null || runtime.routingBusy) return false;
        if (!useReality) return runtime.profile != null;
        if (useAccount) return runtime.account.canConnect();
        return runtime.subscriptions.canUse(System.currentTimeMillis() / 1000) && !runtime.subscriptionBusy();
    }

    private void toggleConnection() {
        if (runtime.up || runtime.reality.active()) {
            if (runtime.auto != null && runtime.auto.model.enabled()) runtime.auto.model.stop(null);
            else runtime.stopAllDirect();
            return;
        }
        if (locked()) return;
        if (!canConnectSelected()) return;
        permissionForReality = useReality;
        permissionForAccount = useAccount;
        try {
            Intent request = VpnService.prepare(this);
            if (request == null) { startSelected(); return; }
            awaitingPermission = true; render(); startActivityForResult(request, VPN_PERMISSION);
        } catch (RuntimeException e) { awaitingPermission = false; toast("Не удалось запросить разрешение VPN."); render(); }
    }

    private void startSelected() {
        if (runtime.up || runtime.reality.active() || runtime.busy || runtime.reality.busy()) return;
        runtime.clearDeferredStop();
        if (permissionForReality) {
            if (permissionForAccount) {
                VpnSubscription.Node selected = runtime.account.selected();
                if (selected != null && runtime.account.canConnect()) {
                    runtime.reality.start(runtime.account.catalog, selected.id, runtime.account.signedInOrigin(), true, runtime.routing);
                }
            } else {
                VpnSubscription.Node selected = runtime.subscriptions.selected();
                if (selected != null && !runtime.subscriptionBusy() && runtime.subscriptions.canUse(System.currentTimeMillis() / 1000)) {
                    VpnSubscriptionSource source = runtime.subscriptions.source();
                    runtime.reality.start(runtime.subscriptions.subscription(), selected.id, source == null ? "" : source.origin, false, runtime.routing);
                }
            }
        } else runtime.connect(true);
    }

    private void chooseImport() {
        if (locked() || runtime.subscriptionBusy()) return;
        new AlertDialog.Builder(this).setTitle("Добавить подписку")
                .setItems(new String[]{"Из буфера обмена", "Ввести ссылку или VLESS", "Открыть файл JSON / VLESS"}, (dialog, which) -> {
                    if (which == 0) paste(true);
                    else if (which == 1) paste(false);
                    else if (which == 2) openFile(FILE_SUBSCRIPTION);
                }).setNegativeButton("Отмена", null).show();
    }

    private void paste(boolean fromClipboard) {
        if (locked() || runtime.subscriptionBusy()) return;
        EditText input = new EditText(this); input.setSaveEnabled(false); input.setSingleLine(false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setHint("https://… или vless://…"); input.setPadding(dp(24), dp(12), dp(24), dp(12));
        if (Build.VERSION.SDK_INT >= 26) input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (fromClipboard) {
            // Access only after the user's explicit menu choice. Never resolve content URIs or intents.
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
                CharSequence value = clip != null && clip.getItemCount() == 1 ? clip.getItemAt(0).getText() : null;
                if (value == null || value.length() == 0) toast("В буфере обмена нет одной текстовой ссылки. Вставь её вручную.");
                else if (value.length() > VpnSubscription.MAX_BYTES) toast("Подписка превышает допустимый размер.");
                else input.setText(value.toString());
            } catch (RuntimeException ignored) {
                toast("Не удалось прочитать буфер. Вставь ссылку вручную.");
            }
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Импорт подписки")
                .setMessage("Ссылка скрыта. Импорт заменяет ранее сохранённую подписку после успешной проверки. VPN не включится автоматически.")
                .setView(input).setNegativeButton("Отмена", null)
                .setPositiveButton("Импортировать", null).create();
        dialog.setOnDismissListener(value -> input.setText(""));
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(value -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(clicked -> {
            if (locked() || runtime.subscriptionBusy()) { dialog.dismiss(); return; }
            if (input.length() > VpnSubscription.MAX_BYTES) { toast("Подписка превышает допустимый размер."); return; }
            String valueText = input.getText().toString().trim();
            if (valueText.isEmpty()) { toast("Введи ссылку или профиль."); return; }
            if (valueText.getBytes(StandardCharsets.UTF_8).length > VpnSubscription.MAX_BYTES) {
                toast("Подписка превышает допустимый размер."); return;
            }
            if (valueText.startsWith("https://")) {
                try {
                    VpnSubscriptionSource source = VpnSubscriptionSource.parse(valueText);
                    dialog.dismiss();
                    confirmSource(source);
                } catch (VpnInputException e) { toast(error(e.code.name())); }
            } else {
                dialog.dismiss();
                beginSubscriptionImport(() -> VpnSubscription.parse(valueText), null);
            }
        }));
        dialog.show();
    }

    private void beginSubscriptionImport(VpnRuntime.Load load, VpnSubscriptionSource source) {
        if (locked() || runtime.subscriptionBusy()) return;
        useReality = true;
        useAccount = false;
        page = PAGE_SUBSCRIPTIONS;
        scroll.scrollTo(0, 0);
        runtime.importSubscription(load, source);
    }

    private void confirmSource(VpnSubscriptionSource source) {
        new AlertDialog.Builder(this).setTitle("Источник подписки")
                .setMessage("Загрузить подписку с " + source.origin + "?\n\nСекретная ссылка будет отправлена только этому HTTPS-сайту. Перенаправления запрещены. VPN не включится автоматически.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Загрузить", (dialog, which) -> beginSubscriptionImport(source::fetch, source)).show();
    }

    private void openFile(int request) {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), request); }
        catch (ActivityNotFoundException e) { toast("На устройстве недоступен выбор файлов."); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == VPN_PERMISSION) {
            awaitingPermission = false;
            if (result == RESULT_OK) startSelected(); else toast("Разрешение VPN не предоставлено.");
            render(); return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null || locked()) return;
        if (request == FILE_SUBSCRIPTION && !runtime.subscriptionBusy()) {
            useReality = true;
            useAccount = false;
            page = PAGE_SUBSCRIPTIONS;
            scroll.scrollTo(0, 0);
            runtime.importSubscriptionFile(data.getData());
        }
        if (request == FILE_WIREGUARD) { useReality = false; useAccount = false; runtime.importWireGuard(data.getData()); }
    }

    private void openAccount(String origin) { openWebsite(origin + "/"); }

    private void openWebsite(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)); }
        catch (ActivityNotFoundException e) { toast("Браузер недоступен."); }
    }
    private void showLicenses() {
        try {
            StringBuilder notices = new StringBuilder();
            for (String name : new String[]{"ANDROID_LIBXRAY_NOTICES.md", "ANDROID_THIRD_PARTY_NOTICES.md"}) {
                try (InputStream input = getAssets().open("licenses/" + name)) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192]; int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (bytes.size() + count > 1_048_576) throw new IllegalStateException();
                        bytes.write(buffer, 0, count);
                    }
                    notices.append(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).append("\n\n");
                }
            }
            TextView text = new TextView(this); text.setText(notices); text.setTextSize(12); text.setTextIsSelectable(true);
            text.setPadding(dp(20), dp(10), dp(20), dp(10));
            ScrollView view = new ScrollView(this); view.addView(text);
            new AlertDialog.Builder(this).setTitle("Лицензии и исходники").setView(view).setPositiveButton("Закрыть", null).show();
        } catch (Exception e) { toast("Тексты лицензий недоступны в этой сборке."); }
    }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    private String date(long seconds) { return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(seconds * 1000)); }

    private String error(String code) {
        switch (code) {
            case "INPUT_TOO_LARGE": return "Подписка превышает допустимый размер.";
            case "SOURCE_NOT_ALLOWED": return "Нужна HTTPS-ссылка AriGram без порта, перенаправлений и дополнительных параметров.";
            case "SUBSCRIPTION_UNAVAILABLE": return "Подписка недоступна: проверь срок, тариф и отзыв ссылки в кабинете.";
            case "NODES_PENDING": return "Серверы ещё не подтвердили доступ. Повтори обновление позже.";
            case "FETCH_FAILED": return "Не удалось загрузить подписку по защищённому соединению.";
            case "EXPIRED": return "Срок VPN-ссылки истёк. Обнови или перевыпусти её в кабинете.";
            case "ROUTING_UNAVAILABLE": return "Не удалось применить правила приложений. Проверь список установленных приложений и выбери область VPN заново.";
            case "ENGINE_UNAVAILABLE": return "Не удалось подтвердить запуск VPN. Проверь сеть и системное разрешение.";
            default: return "Формат подписки не поддерживается или содержит недопустимые параметры.";
        }
    }

    private LinearLayout panel(LinearLayout parent, boolean hero) {
        LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(20), dp(20), dp(20), dp(20));
        GradientDrawable background = hero ? new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xff21182e, 0xff6238b5}) : rounded(SURFACE, 24);
        background.setCornerRadius(dp(24));
        if (hero) background.setStroke(dp(1), 0xff8969da);
        view.setBackground(background);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2)); return view;
    }
    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable value = new GradientDrawable(); value.setColor(color); value.setCornerRadius(dp(radius)); return value;
    }
    private TextView text(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color);
        view.setLineSpacing(dp(3), 1); if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2)); return view;
    }
    private void warning(LinearLayout parent, String value) { TextView view = text(parent, value, 13, 0xff9c4268, false); view.setPadding(0, dp(10), 0, dp(6)); }
    private void space(LinearLayout parent, int height) { parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height))); }
    private void button(LinearLayout parent, String label, Runnable action, boolean enabled, boolean primary) {
        Button view = new Button(this); view.setText(label); view.setAllCaps(false); view.setTextSize(14);
        view.setTextColor(primary ? VIOLET : INK); view.setGravity(Gravity.CENTER);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x228758f4), rounded(primary ? Color.WHITE : BUTTON, 14), null));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(50)); params.topMargin = dp(8);
        parent.addView(view, params); view.setEnabled(enabled); view.setAlpha(enabled ? 1f : .45f);
        view.setOnClickListener(clicked -> action.run());
    }
}
