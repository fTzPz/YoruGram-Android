package app.arigram.vpn;

public final class VpnControlEpochTest {
    private static int checks;
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    public static void main(String[] args) {
        VpnControlEpoch session = new VpnControlEpoch();
        check(session.accept(17, "HTTPS_VERIFIED", false), "new UI can observe existing service");
        session.stop();
        check(!session.accept(17, "HTTPS_VERIFIED", false), "late ready after local OFF rejected");
        check(!session.accept(17, "STARTING", false), "late start after local OFF rejected");
        check(session.accept(17, "STOPPING", false), "native stop acknowledgement accepted");
        session.start(18);
        check(!session.accept(0, "IDLE", false), "fresh bound idle cannot overwrite pending START");
        check(!session.accept(17, "HTTPS_VERIFIED", false), "old process cannot mark new connection ready");
        check(!session.accept(17, "STOPPING", true), "old process STOP cannot cancel new session");
        check(session.accept(18, "STARTING", false), "current start accepted");
        check(session.accept(18, "STOPPING", true), "notification/system revoke STOP dominates");
        check(!session.accept(18, "HTTPS_VERIFIED", false), "late probe cannot override remote STOP");
        session.start(19); check(session.accept(19, "HTTPS_VERIFIED", false), "only explicit fresh start re-arms desired state");
        System.out.println("AriVPN control epoch: " + checks + " deterministic binder/start/OFF/revoke ordering checks passed.");
    }
}
