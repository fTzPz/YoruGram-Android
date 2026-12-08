package app.arigram.vpn;

/** Active catalogue for this process. Failed or stale updates cannot replace a valid selection. */
public final class VpnSubscriptionState {
    private long generation;
    private VpnSubscription subscription;
    private VpnSubscriptionSource source;
    private String selectedId;
    private boolean busy;
    private boolean accessBlocked;
    private VpnInputException.Code error;
    private long updatedAt;

    public synchronized long begin() { busy = true; error = null; return ++generation; }

    public synchronized boolean apply(long request, VpnSubscription value, VpnSubscriptionSource newSource, long now) {
        if (request != generation) return false;
        subscription = value;
        source = newSource;
        if (value.find(selectedId) == null) selectedId = value.nodes.get(0).id;
        updatedAt = now;
        error = null;
        busy = false;
        accessBlocked = false;
        return true;
    }

    public synchronized boolean fail(long request, VpnInputException.Code code) {
        if (request != generation) return false;
        busy = false;
        error = code;
        if (code == VpnInputException.Code.SUBSCRIPTION_UNAVAILABLE || code == VpnInputException.Code.NODES_PENDING) {
            accessBlocked = true;
        }
        return true;
    }

    synchronized void restore(SavedVpnSubscription saved) {
        subscription = saved.local;
        source = saved.source;
        selectedId = saved.selectedId;
        updatedAt = saved.updatedAt;
    }

    public synchronized void select(String id) {
        if (subscription != null && subscription.find(id) != null) selectedId = id;
    }

    public synchronized void forget() {
        ++generation;
        subscription = null; source = null; selectedId = null;
        busy = false; accessBlocked = false; error = null; updatedAt = 0;
    }

    public synchronized VpnSubscription subscription() { return subscription; }
    public synchronized VpnSubscriptionSource source() { return source; }
    synchronized String selectedId() { return selectedId; }
    public synchronized VpnSubscription.Node selected() { return subscription == null ? null : subscription.find(selectedId); }
    public synchronized boolean busy() { return busy; }
    synchronized boolean accessBlocked() { return accessBlocked; }
    public synchronized VpnInputException.Code error() { return error; }
    public synchronized long updatedAt() { return updatedAt; }
    public synchronized boolean canUse(long now) {
        return subscription != null && !subscription.isExpired(now) && !accessBlocked;
    }
}
