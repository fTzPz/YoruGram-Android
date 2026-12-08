package app.arigram.vpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Executors;

/** Separate consent UI for the standalone VPN app; never displays either bearer. */
final class NativeCloudDialog {
    private static NativeCloudState instance;
    static synchronized NativeCloudState state(Context context) {
        if (instance == null) {
            VpnSubscriptionStore store = VpnSubscriptionStore.nativeCloud(context.getApplicationContext());
            Handler handler = new Handler(Looper.getMainLooper());
            instance = new NativeCloudState(handler::post, Executors.newSingleThreadExecutor(), new NativeCloudState.Storage() {
                public byte[] load() throws Exception { return store.loadPayload(); }
                public void save(byte[] value) throws Exception { store.savePayload(value); }
                public void remove() throws Exception { store.remove(); }
            }, NativeCloudClient::new);
        }
        return instance;
    }

    private final Activity activity;
    private final NativeCloudState state;
    private final Dialog dialog;
    private final LinearLayout content;
    private final Runnable changed = this::render;
    private static final List<String> THEMES = List.of("system", "light", "dark", "amoled");

    NativeCloudDialog(Activity activity, NativeCloudState state) {
        this.activity = activity; this.state = state;
        dialog = new Dialog(activity); dialog.setTitle("AriGram Cloud · AriVPN");
        ScrollView scroll = new ScrollView(activity); content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL); int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad); scroll.addView(content); dialog.setContentView(scroll);
        dialog.setOnDismissListener(ignored -> state.removeListener(changed));
    }
    void show() {
        state.addListener(changed); render(); dialog.show();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        if (state.linked() && !state.busy) state.refresh();
    }
    void dismiss() { state.removeListener(changed); dialog.dismiss(); }
    private void label(String value) { TextView text = new TextView(activity); text.setText(value); text.setPadding(0, 8, 0, 8); content.addView(text); }
    private void button(String text, boolean enabled, Runnable action) {
        Button button = new Button(activity); button.setText(text); button.setEnabled(enabled);
        button.setOnClickListener(v -> action.run()); content.addView(button);
    }
    private void open(String url) {
        try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (RuntimeException e) { new AlertDialog.Builder(activity).setMessage("Открой кабинет в браузере: " + state.origin()).setPositiveButton("Понятно", null).show(); }
    }
    private void render() {
        content.removeAllViews();
        label("AriGram Cloud · отдельный клиент AriVPN");
        label("Синхронизируются тема и отметки избранных узлов. Настройки текста и акцента кабинета сохраняются без изменения. Ключи VPN, ссылки подписки и платежные права не синхронизируются.");
        label(state.message);
        if (state.unreadable) {
            button("Открыть кабинет для отзыва", state.origin() != null, () -> open(state.origin() + "/#cloud-native"));
            button("Удалить нечитаемую запись", !state.busy, () -> new AlertDialog.Builder(activity)
                    .setMessage("Сначала отзови Cloud для этого профиля в кабинете. Удаление нечитаемой записи не подтверждает серверный отзыв.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Удалить запись", (d, w) -> state.clearUnreadable()).show());
        } else if (!state.hasRecord()) {
            button("Запросить отдельное разрешение Cloud", state.canStart(), state::start);
            if (!state.canStart() && !state.busy) label("Сначала войди в аккаунт AriGram через раздел VPN-входа.");
        } else if (state.pending()) {
            if (state.code != null) {
                label(state.code); button("Подтвердить Cloud в браузере", true, () -> open(state.verificationUrl));
            }
            button("Повторить запрос кода", !state.busy, state::requestApproval);
            button("Проверить разрешение", !state.busy, state::refresh);
            button("Отменить запрос Cloud", true, state::revoke);
        } else if (state.revoking()) {
            button("Повторить отзыв Cloud", !state.busy, state::revoke);
        } else if (state.linked()) {
            if (state.editor.remote != null) renderEditor();
            button("Получить изменения Cloud", !state.busy, state::refresh);
            button("Отозвать Cloud для клиента", !state.busy, () -> new AlertDialog.Builder(activity)
                    .setMessage("Отозвать отдельное разрешение Cloud и закрыть его локальный черновик?")
                    .setNegativeButton("Отмена", null).setPositiveButton("Отозвать", (d, w) -> state.revoke()).show());
            button("Пауза и удаление в кабинете", true, () -> open(state.origin() + "/#cloud-panel"));
        }
        button("Закрыть", true, dialog::dismiss);
    }
    private void renderEditor() {
        CloudDocument.Editor editor = state.editor;
        Spinner theme = new Spinner(activity);
        theme.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item,
                Arrays.asList("Как в системе", "Светлая", "Тёмная", "AMOLED")));
        theme.setSelection(THEMES.indexOf(editor.draft.theme)); theme.setEnabled(!state.busy); content.addView(theme);
        label("Избранное отмечается звёздочкой в списке серверов аккаунта. Подключение и права доступа оно не меняет.");
        TreeSet<String> ids = new TreeSet<>(editor.remote.available); ids.addAll(editor.draft.favorites);
        List<CheckBox> favorites = new ArrayList<>();
        for (String id : ids) {
            CheckBox item = new CheckBox(activity); item.setTag(id);
            item.setText(id + (editor.remote.available.contains(id) ? "" : " (удалён из каталога)"));
            item.setChecked(editor.draft.favorites.contains(id)); item.setEnabled(!state.busy);
            favorites.add(item); content.addView(item);
        }
        if (ids.isEmpty()) label("В собственном каталоге пока нет узлов.");
        CheckBox consent = new CheckBox(activity);
        consent.setText("Разрешаю включить или возобновить синхронизацию этих настроек через сервер AriGram.");
        consent.setChecked(editor.consent); consent.setEnabled(!state.busy); content.addView(consent);
        Runnable capture = () -> {
            List<String> selected = new ArrayList<>(); for (CheckBox item : favorites) if (item.isChecked()) selected.add((String) item.getTag());
            try { editor.edit(THEMES.get(theme.getSelectedItemPosition()), selected, consent.isChecked()); }
            catch (Exception ignored) { /* Only known enum values and validated IDs are presented. */ }
        };
        theme.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) { }
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!THEMES.get(position).equals(editor.draft.theme)) capture.run();
            }
        });
        favorites.forEach(item -> item.setOnCheckedChangeListener((v, checked) -> capture.run()));
        consent.setOnCheckedChangeListener((v, checked) -> capture.run());
        if (editor.conflict) {
            label("Есть другая версия Cloud. Черновик сохранён. При паузе или удалении нужно снова дать согласие.");
            button("Принять версию Cloud", !state.busy, () -> new AlertDialog.Builder(activity)
                    .setMessage("Заменить твой черновик версией Cloud?").setNegativeButton("Отмена", null)
                    .setPositiveButton("Принять", (d, w) -> state.acceptRemote()).show());
            button("Сохранить мой вариант", !state.busy, () -> {
                capture.run();
                if (!editor.consent) { label("Для сохранения нужно отдельное согласие на синхронизацию."); return; }
                new AlertDialog.Builder(activity).setMessage("Заменить текущую версию Cloud твоим черновиком?")
                        .setNegativeButton("Отмена", null).setPositiveButton("Сохранить", (d, w) -> { editor.rebaseDraft(); state.save(); }).show();
            });
        } else button("Сохранить в Cloud", !state.busy, () -> { capture.run(); state.save(); });
    }
}
