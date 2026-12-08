package app.arigram.vpn;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** Durable, separate Cloud credential. All public methods run on the UI executor. */
final class NativeCloudState {
    interface Storage { byte[] load() throws Exception; void save(byte[] value) throws Exception; void remove() throws Exception; }
    interface Clients { NativeCloudClient open(String origin) throws IOException; }
    private final Executor ui, worker;
    private final Storage storage;
    private final Clients clients;
    private final List<Runnable> listeners = new ArrayList<>();
    private Record record;
    private VpnPairingClient.Access vpn;
    private String binding;
    private boolean identityKnown;
    // UI increments invalidate queued work as well as late UI completions.
    private volatile long generation;
    boolean busy = true, unreadable;
    String message = "Открываем защищённую запись Cloud…";
    String code, verificationUrl;
    CloudDocument.Editor editor = new CloudDocument.Editor();
    private CloudDocument.Preferences applied = CloudDocument.defaults();
    private boolean verified, checked;

    private static final class Record {
        final VpnPairingClient.Access access;
        final String binding, phase;
        final CloudDocument.Preferences draft;
        final long revision;
        Record(VpnPairingClient.Access access, String binding, String phase, CloudDocument.Preferences draft, long revision) {
            this.access = access; this.binding = binding; this.phase = phase; this.draft = draft; this.revision = revision;
        }
        Record phase(String value) { return new Record(access, binding, value, draft, revision); }
        byte[] encode() {
            JsonObject value = new JsonObject(); value.addProperty("version", 1); value.addProperty("binding", binding);
            byte[] raw = access.encode();
            try { value.addProperty("access", new String(raw, StandardCharsets.US_ASCII)); }
            finally { Arrays.fill(raw, (byte) 0); }
            value.addProperty("phase", phase); value.add("draft", draft == null ? null : draft.json());
            value.addProperty("revision", revision); return value.toString().getBytes(StandardCharsets.UTF_8);
        }
        static Record decode(byte[] payload) throws IOException {
            if (payload.length > 32768) throw new IOException();
            Map<String, Object> value = CloudJson.object(new String(payload, StandardCharsets.UTF_8),
                    "version", "binding", "access", "phase", "draft", "revision");
            if (value.size() != 6 || !Long.valueOf(1).equals(value.get("version")) || !(value.get("binding") instanceof String)
                    || !((String) value.get("binding")).matches("[a-f0-9]{64}") || !(value.get("access") instanceof String)
                    || !(value.get("phase") instanceof String) || !(value.get("revision") instanceof Long)
                    || (Long) value.get("revision") < 0 || (Long) value.get("revision") > CloudDocument.MAX_REVISION) throw new IOException();
            String phase = CloudDocument.choice((String) value.get("phase"), "pending", "active", "revoking");
            VpnPairingClient.Access access = VpnPairingClient.Access.decode(((String) value.get("access")).getBytes(StandardCharsets.US_ASCII));
            return new Record(access, (String) value.get("binding"), phase,
                    value.get("draft") == null ? null : CloudDocument.Preferences.parse(value.get("draft")), (Long) value.get("revision"));
        }
    }

    NativeCloudState(Executor ui, Executor worker, Storage storage, Clients clients) {
        this.ui = ui; this.worker = worker; this.storage = storage; this.clients = clients;
        worker.execute(() -> {
            byte[] payload = null;
            try {
                payload = storage.load(); Record saved = payload == null ? null : Record.decode(payload);
                ui.execute(() -> {
                    record = saved; busy = false; message = "Cloud выключен для этого клиента.";
                    if (saved != null && saved.draft != null) {
                        editor.draft = saved.draft; editor.revision = saved.revision; editor.dirty = true;
                        editor.consent = false;
                    }
                    if (saved != null && !saved.phase.equals("active")) revoke();
                    else { reconcile(); changed(); }
                });
            } catch (Exception e) { ui.execute(() -> { unreadable = true; busy = false; message = "Не удалось открыть журнал Cloud. Отзови разрешение в кабинете перед очисткой записи."; changed(); }); }
            finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
        });
    }
    void addListener(Runnable value) { if (!listeners.contains(value)) listeners.add(value); }
    void removeListener(Runnable value) { listeners.remove(value); }
    private void changed() { for (Runnable listener : new ArrayList<>(listeners)) listener.run(); }

    void bind(VpnPairingClient.Access access, String identity, boolean known) {
        boolean different = !java.util.Objects.equals(binding, identity);
        vpn = access; binding = identity; identityKnown = known || access != null;
        if (different) { applied = CloudDocument.defaults(); verified = false; checked = false; }
        reconcile();
    }
    private void reconcile() {
        if (!identityKnown || record == null || unreadable) return;
        if (!record.binding.equals(binding)) {
            verified = false; applied = CloudDocument.defaults(); editor = new CloudDocument.Editor();
            if (!record.phase.equals("revoking")) revoke();
        } else if (!busy && !verified && !checked && record.phase.equals("active")) refresh();
    }
    boolean canStart() { return !busy && !unreadable && record == null && vpn != null && binding != null; }
    boolean linked() { return record != null && record.phase.equals("active") && record.binding.equals(binding); }
    boolean pending() { return record != null && record.phase.equals("pending"); }
    boolean hasRecord() { return record != null; }
    boolean revoking() { return record != null && record.phase.equals("revoking"); }
    String origin() { return record == null ? (vpn == null ? null : vpn.origin) : record.access.origin; }
    String theme() { return applied.theme; }
    boolean favorite(String id) { return applied.favorites.contains(id); }

    void start() {
        if (!canStart()) return;
        try {
            NativeCloudClient client = clients.open(vpn.origin);
            record = new Record(client.prepare(), binding, "pending", null, 0);
            requestApproval();
        } catch (IOException e) { message = "Не удалось подготовить безопасный запрос Cloud."; changed(); }
    }
    void requestApproval() {
        if (busy || !pending() || vpn == null || !record.binding.equals(binding)) return;
        Record current = record; VpnPairingClient.Access nativeAccess = vpn; long request = ++generation;
        busy = true; message = "Сохраняем отдельный ключ и запрашиваем разрешение Cloud…"; changed();
        worker.execute(() -> {
            try {
                if (request != generation) return;
                persist(current); NativeCloudClient client = clients.open(current.access.origin);
                if (request != generation) return;
                NativeCloudClient.Approval approval = client.start(nativeAccess, current.access);
                if (request != generation) return;
                if (approval.active) persist(current.phase("active"));
                ui.execute(() -> {
                    if (request != generation) return;
                    busy = false; code = approval.code; verificationUrl = approval.url;
                    if (approval.active) { record = current.phase("active"); refresh(); }
                    else { message = "Введи код Cloud в кабинете того же аккаунта. Затем нажми «Проверить разрешение»."; changed(); }
                });
            } catch (Exception e) { failed(request, e, "Запрос не подтверждён. Повтори запрос или отмени его; ключ остаётся в защищённом журнале."); }
        });
    }
    void refresh() {
        if (busy || record == null || !record.binding.equals(binding) || revoking()) return;
        Record current = record; long request = ++generation;
        busy = true; checked = true; message = "Проверяем разрешение и получаем Cloud…"; changed();
        worker.execute(() -> {
            try {
                if (request != generation) return;
                NativeCloudClient client = clients.open(current.access.origin);
                if (request != generation) return;
                if (!client.active(current.access)) {
                    ui.execute(() -> { if (request == generation) { busy = false; message = "Разрешение ещё ожидает подтверждения в кабинете."; changed(); } }); return;
                }
                if (request != generation) return;
                Record active = current.phase("active");
                persist(active);
                if (request != generation) return;
                CloudDocument value = client.read(current.access);
                ui.execute(() -> {
                    if (request != generation) return;
                    record = active; busy = false; verified = true; code = null; verificationUrl = null;
                    editor.receive(value);
                    if (value.enabled && value.preferences != null) applied = value.preferences;
                    message = editor.conflict ? "Есть другая версия Cloud. Твой черновик сохранён; выбери способ разрешения конфликта."
                            : value.enabled ? "Cloud включён. Версия " + value.revision + ". Тема и избранное применены."
                            : "Синхронизация выключена или приостановлена. Для сохранения нужно отдельное согласие.";
                    changed();
                });
            } catch (Exception e) { failed(request, e, "Не удалось обновить Cloud. Черновик сохранён; можно повторить."); }
        });
    }
    void save() {
        if (busy || !linked() || !verified) return;
        final JsonObject body;
        try { body = editor.saveBody(); }
        catch (IOException e) { message = "Нужно согласие и актуальная версия. Сначала разреши конфликт."; changed(); return; }
        Record current = new Record(record.access, record.binding, "active", editor.draft, editor.revision);
        record = current; List<String> nodes = editor.remote.available; long request = ++generation;
        busy = true; message = "Сохраняем настройки Cloud…"; changed();
        worker.execute(() -> {
            try {
                if (request != generation) return;
                persist(current);
                if (request != generation) return;
                CloudDocument value = clients.open(current.access.origin).save(current.access, body, nodes);
                if (request != generation) return;
                Record clean = new Record(current.access, current.binding, "active", null, value.revision); persist(clean);
                ui.execute(() -> {
                    if (request != generation) return;
                    record = clean; busy = false; editor.saved(value); applied = value.preferences;
                    message = "Сохранено в Cloud. Версия " + value.revision + "."; changed();
                });
            } catch (Exception e) {
                boolean conflict = e instanceof VpnPairingClient.Failure && ((VpnPairingClient.Failure) e).status == 409;
                if (conflict) ui.execute(() -> { if (request == generation) { busy = false; editor.conflict = true; refresh(); } });
                else failed(request, e, "Сохранение не подтверждено. Черновик сохранён; повтор той же версии безопасен.");
            }
        });
    }
    void acceptRemote() {
        if (busy || record == null || editor.remote == null) return;
        editor.acceptRemote();
        Record clean = new Record(record.access, record.binding, record.phase, null, editor.revision);
        record = clean; long request = ++generation; busy = true; changed();
        worker.execute(() -> {
            try {
                if (request != generation) return;
                persist(clean);
                ui.execute(() -> { if (request == generation) { busy = false; message = "Принята версия Cloud. Несохранённый черновик закрыт."; changed(); } });
            } catch (Exception e) { failed(request, e, "Не удалось закрыть сохранённый черновик. Повтори принятие версии Cloud."); }
        });
    }
    void revoke() {
        if (record == null) return;
        Record closing = record.phase("revoking"); record = closing; long request = ++generation;
        verified = false; applied = CloudDocument.defaults(); editor = new CloudDocument.Editor();
        code = null; verificationUrl = null; busy = true; message = "Отзываем только разрешение Cloud…"; changed();
        worker.execute(() -> {
            try {
                if (request != generation) return;
                persist(closing);
                if (request != generation) return;
                clients.open(closing.access.origin).revoke(closing.access);
                if (request != generation) return;
                storage.remove();
                ui.execute(() -> { if (request == generation) { record = null; busy = false; message = "Разрешение Cloud отозвано. Для нового подключения нужен новый запрос."; changed(); } });
            } catch (Exception e) { failed(request, e, "Отзыв Cloud не подтверждён. Журнал сохранён; повтори отзыв. Новый запрос пока заблокирован."); }
        });
    }
    void clearUnreadable() {
        if (busy || !unreadable) return;
        busy = true; changed();
        worker.execute(() -> {
            try { storage.remove(); ui.execute(() -> { unreadable = false; busy = false; message = "Локальная запись Cloud удалена. Проверь отзыв разрешения в кабинете."; changed(); }); }
            catch (Exception e) { ui.execute(() -> { busy = false; message = "Не удалось удалить запись Cloud."; changed(); }); }
        });
    }
    private void persist(Record current) throws Exception {
        byte[] value = current.encode();
        try { storage.save(value); } finally { Arrays.fill(value, (byte) 0); }
    }
    private void failed(long request, Exception e, String text) {
        boolean unauthorized = e instanceof VpnPairingClient.Failure && ((VpnPairingClient.Failure) e).status == 401;
        ui.execute(() -> {
            if (request != generation) return;
            busy = false;
            if (unauthorized && record != null && !revoking()) {
                verified = false; applied = CloudDocument.defaults();
                message = "Разрешение Cloud истекло или отозвано. Отмени старую запись перед новым запросом.";
                // Retain the recovery record. No automatic new grant or consent.
                record = record.phase("revoking"); editor = new CloudDocument.Editor();
            } else message = text;
            changed();
        });
    }
}
