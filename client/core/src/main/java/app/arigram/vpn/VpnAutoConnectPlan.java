package app.arigram.vpn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Protected desired-state record; it contains bindings, never profile credentials. */
final class VpnAutoConnectPlan {
    enum Kind { OFF, ACCOUNT, SUBSCRIPTION, WIREGUARD }
    final Kind kind;
    final String binding, node;
    final int failures;
    final long retryAt;

    private VpnAutoConnectPlan(Kind kind, String binding, String node, int failures, long retryAt) {
        this.kind = kind; this.binding = binding; this.node = node; this.failures = failures; this.retryAt = retryAt;
    }
    static VpnAutoConnectPlan off() { return new VpnAutoConnectPlan(Kind.OFF, "", "", 0, 0); }
    static VpnAutoConnectPlan arm(Kind kind, String binding, String node) throws IOException {
        if (kind == null || kind == Kind.OFF || binding == null || !binding.matches("[a-f0-9]{64}")
                || node == null || (kind == Kind.WIREGUARD ? !node.isEmpty() : !node.matches("[a-z0-9][a-z0-9-]{0,31}"))) throw new IOException();
        return new VpnAutoConnectPlan(kind, binding, node, 0, 0);
    }
    boolean enabled() { return kind != Kind.OFF; }
    boolean ready(long now) { return retryAt <= now || retryAt > now + 300; }
    VpnAutoConnectPlan beforeAttempt(long now) {
        int next = Math.min(failures + 1, 7);
        return new VpnAutoConnectPlan(kind, binding, node, next, now + Math.min(300, 5L << (next - 1)));
    }
    VpnAutoConnectPlan success() { return new VpnAutoConnectPlan(kind, binding, node, 0, 0); }
    byte[] encode() {
        return ("ARIVPN-AUTO-1\n" + kind.name() + "\n" + binding + "\n" + node + "\n" + failures + "\n" + retryAt)
                .getBytes(StandardCharsets.US_ASCII);
    }
    static VpnAutoConnectPlan decode(byte[] payload) throws IOException {
        if (payload.length > 200) throw new IOException();
        String[] parts = new String(payload, StandardCharsets.US_ASCII).split("\n", -1);
        try {
            if (parts.length != 6 || !parts[0].equals("ARIVPN-AUTO-1") || !parts[4].matches("[0-7]")
                    || !parts[5].matches("0|[1-9][0-9]{0,11}")) throw new IOException();
            Kind kind = Kind.valueOf(parts[1]);
            int failures = Integer.parseInt(parts[4]);
            long retryAt = Long.parseLong(parts[5]);
            if (kind == Kind.OFF) {
                if (!parts[2].isEmpty() || !parts[3].isEmpty() || failures != 0 || retryAt != 0) throw new IOException();
                return off();
            }
            VpnAutoConnectPlan plan = arm(kind, parts[2], parts[3]);
            if ((failures == 0) != (retryAt == 0)) throw new IOException();
            return new VpnAutoConnectPlan(plan.kind, plan.binding, plan.node, failures, retryAt);
        } catch (IllegalArgumentException e) { throw new IOException(); }
    }
}
