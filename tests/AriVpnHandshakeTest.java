package org.telegram.ui;

public final class AriVpnHandshakeTest {
    public static void main(String[] args) {
        long now = 1_800_000_000_000L;
        expect(0, now, false);
        expect(-1, now, false);
        expect(now + 1, now, false);
        expect(now - 180_001, now, false);
        expect(now - 180_000, now, true);
        expect(now - 10_000, now, true);
        expect(now, now, true);
        System.out.println("7 WireGuard handshake freshness checks passed");
    }

    private static void expect(long handshakeTime, long now, boolean recent) {
        if (AriVpnHandshake.isRecent(handshakeTime, now) != recent) {
            throw new AssertionError("Unexpected freshness for timestamp " + handshakeTime);
        }
    }
}
