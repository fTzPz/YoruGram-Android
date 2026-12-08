package app.arigram.vpn;

/** Local OFF and a newer start take precedence over delayed binder state messages. */
final class VpnControlEpoch {
    private long request;
    private boolean stopped;
    long request() { return request; }
    void start(long id) { if (id <= 0) throw new IllegalArgumentException(); request = id; stopped = false; }
    void stop() { stopped = true; }
    boolean accept(long id, String state, boolean remoteStop) {
        if (request != 0 && id != request) return false;
        if (request == 0) request = id;
        stopped |= remoteStop;
        return !stopped || state.equals("STOPPING") || state.equals("IDLE") || state.equals("FAILED");
    }
}
