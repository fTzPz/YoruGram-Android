package app.arigram.vpn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit, session-only failover. Every candidate must belong to the same current subscription. */
final class VpnSmartConnect {
    static final int MAX_ATTEMPTS = 3;
    static final long METRIC_AGE_MS = 600_000;
    enum Link { WAIT, HEALTHY, DEGRADED, IDLE, FAILED }
    static final class Snapshot {
        String binding, node;
        List<String> nodes = List.of();
        boolean valid, lockdown, userStop;
        Link link = Link.WAIT;
        int failures;
        long latency = -1, checkedAt;
    }
    interface Tunnel {
        Snapshot snapshot();
        void switchUnderLockdown();
        void connectUnderLockdown(String node);
    }
    private static final class Metric {
        final long latency, observed;
        Metric(long latency, long observed) { this.latency = latency; this.observed = observed; }
    }
    private final VpnPathHealth.Dispatch ui;
    private final Tunnel tunnel;
    private final Runnable changed, tick = this::step;
    private final Map<String, Metric> metrics = new HashMap<>();
    private final Set<String> tried = new HashSet<>();
    private String binding, metricBinding, pending;
    private long notBefore, transitionDeadline, lastObservation;
    private boolean enabled, waitingStop, connecting;
    int attempts;
    String message;

    VpnSmartConnect(VpnPathHealth.Dispatch ui, Tunnel tunnel, Runnable changed) {
        this.ui = ui; this.tunnel = tunnel; this.changed = changed;
    }
    boolean enabled() { return enabled; }
    void observe() {
        Snapshot s = tunnel.snapshot();
        if (s.binding == null || !s.binding.equals(metricBinding)) {
            metrics.clear(); metricBinding = s.binding; lastObservation = 0;
        }
        if (s.link == Link.DEGRADED || s.link == Link.FAILED) metrics.remove(s.node);
        if (s.valid && s.link == Link.HEALTHY && s.node != null && s.nodes.contains(s.node)
                && s.latency >= 0 && s.checkedAt > 0 && s.checkedAt != lastObservation) {
            metrics.keySet().retainAll(s.nodes);
            if (metrics.size() < 512 || metrics.containsKey(s.node))
                metrics.put(s.node, new Metric(s.latency, ui.elapsedMillis()));
            lastObservation = s.checkedAt;
        }
        wake();
    }
    long measuredMillis(String node) {
        Metric metric = metrics.get(node);
        return metric != null && ui.elapsedMillis() - metric.observed < METRIC_AGE_MS ? metric.latency : -1;
    }
    boolean arm() {
        Snapshot s = tunnel.snapshot();
        if (enabled || s.binding == null || s.binding.trim().isEmpty() || !s.valid || !s.lockdown || s.userStop || s.node == null || s.nodes.size() < 2
                || !s.nodes.contains(s.node) || (s.link != Link.HEALTHY && s.link != Link.DEGRADED)) return false;
        binding = s.binding; tried.clear(); tried.add(s.node); attempts = 0;
        pending = null; waitingStop = connecting = false; enabled = true;
        message = "Smart Connect: до трёх других узлов, только при Android lockdown. Замеры — полный HTTPS-обмен.";
        changed.run(); wake(); return true;
    }
    void stop() { if (enabled) end("Smart Connect выключен. Новое подключение требует команды пользователя."); }
    private void end(String reason) {
        enabled = false; pending = null; waitingStop = connecting = false; ui.remove(tick);
        message = reason; changed.run();
    }
    private void wake() { ui.remove(tick); if (enabled) ui.later(tick, 100); }
    private void later() { ui.remove(tick); if (enabled) ui.later(tick, 1_000); }
    private void step() {
        if (!enabled) return;
        Snapshot s = tunnel.snapshot();
        if (!s.valid || s.binding == null || !s.binding.equals(binding) || s.userStop) {
            end("Smart Connect остановлен: доступ изменён, отозван, истёк или получена команда отключения."); return;
        }
        if (!s.lockdown) { end("Smart Connect остановлен: Android lockdown не подтверждён."); return; }
        long now = ui.elapsedMillis();
        if (pending != null && !s.nodes.contains(pending)) { end("Выбранный узел удалён из подписки. Подключение отменено."); return; }
        if (waitingStop) {
            if (s.link == Link.IDLE || s.link == Link.FAILED) waitingStop = false;
            else if (now >= transitionDeadline) { end("Остановка предыдущего туннеля не подтверждена. Автоматический запуск отменён."); return; }
            else { later(); return; }
        }
        if (pending != null && !connecting) {
            if (s.link != Link.IDLE && s.link != Link.FAILED) {
                end("Состояние туннеля изменилось во время паузы. Попытка отменена."); return;
            }
            if (now < notBefore) { later(); return; }
            connecting = true; transitionDeadline = now + 45_000;
            tunnel.connectUnderLockdown(pending); later(); return;
        }
        if (connecting) {
            if ((s.link == Link.HEALTHY || s.link == Link.DEGRADED) && !pending.equals(s.node)) {
                end("Активен другой узел. Автоматическое переключение остановлено."); return;
            }
            if (s.link == Link.HEALTHY && pending.equals(s.node)) {
                connecting = false; pending = null;
                message = "Smart Connect: HTTPS через выбранный узел проверен. Осталось попыток: " + (MAX_ATTEMPTS - attempts);
                changed.run(); later(); return;
            }
            if (s.link == Link.WAIT && now < transitionDeadline) { later(); return; }
            // A timeout never authorizes destroying an interface whose stop was not acknowledged.
            if (s.link == Link.WAIT) { end("Запуск не завершился за 45 с. Автоматические попытки остановлены."); return; }
            if (s.link == Link.DEGRADED && s.failures < 2) {
                if (now >= transitionDeadline) { end("За 45 с не получено подтверждение качества. Попытки остановлены."); return; }
                later(); return;
            }
            connecting = false; pending = null;
        }
        if (s.link == Link.WAIT || s.link == Link.HEALTHY || (s.link == Link.DEGRADED && s.failures < 2)) { later(); return; }
        List<String> candidates = new ArrayList<>();
        for (String id : s.nodes) if (!tried.contains(id)) candidates.add(id);
        candidates.sort((left, right) -> {
            long a = measuredMillis(left), b = measuredMillis(right);
            return Long.compare(a < 0 ? Long.MAX_VALUE : a, b < 0 ? Long.MAX_VALUE : b);
        });
        if (attempts >= MAX_ATTEMPTS || candidates.isEmpty()) {
            end("Smart Connect: лимит попыток исчерпан. Интерфейс не выдаётся за проверенное соединение; выбери дальнейшее действие."); return;
        }
        pending = candidates.get(0); tried.add(pending); attempts++;
        notBefore = now + (5_000L << (attempts - 1)); transitionDeadline = now + 15_000;
        waitingStop = s.link != Link.IDLE && s.link != Link.FAILED;
        message = "Smart Connect: попытка " + attempts + " из " + MAX_ATTEMPTS + "; пауза перед следующим узлом.";
        changed.run();
        if (waitingStop) tunnel.switchUnderLockdown();
        later();
    }
}
