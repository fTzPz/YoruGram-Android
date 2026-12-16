package app.arigram.vpn;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Network and use-case checks carried by Orbit subscription manifests. */
public final class OrbitChecks {
    public static final String ACCEPT = "application/vnd.arivpn.orbit.streaming+json, application/vnd.arivpn.orbit.games+json, application/vnd.arivpn.orbit.services+json, application/vnd.arivpn.orbit+json, application/json";
    private static final Set<String> NETWORKS = new HashSet<>(Arrays.asList(
            "wifi", "t2_mobile", "mts_mobile", "beeline_mobile", "megafon_mobile", "yota_mobile", "other_mobile"));
    private static final Set<String> SCENARIOS = new HashSet<>(Arrays.asList(
            "access", "youtube", "messengers", "fast", "gaming"));
    private static final Set<String> SERVICES = new HashSet<>(Arrays.asList("chatgpt", "tiktok", "discord", "telegram"));

    private static final Set<String> GAMES = new HashSet<>(Arrays.asList("minecraft", "microsoft"));

    private OrbitChecks() {}

    static Map<String, Set<String>> parse(Object value, boolean services, boolean games, boolean streaming) throws VpnInputException {
        if (!(value instanceof Map)) throw VpnSubscription.invalid();
        Map<String, Set<String>> checks = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (!NETWORKS.contains(entry.getKey()) || !(entry.getValue() instanceof List)) throw VpnSubscription.invalid();
            Set<String> scenarios = new HashSet<>();
            for (Object item : (List<?>) entry.getValue()) {
                boolean known = SCENARIOS.contains(item) || (services && SERVICES.contains(item))
                        || (games && GAMES.contains(item)) || (streaming && "streaming".equals(item));
                if (!known || !scenarios.add((String) item)) throw VpnSubscription.invalid();
            }
            if (scenarios.isEmpty()) throw VpnSubscription.invalid();
            checks.put((String) entry.getKey(), Collections.unmodifiableSet(scenarios));
        }
        return Collections.unmodifiableMap(checks);
    }

    static boolean matches(Map<String, Set<String>> checks, String network, String scenario) {
        if (network.isEmpty() && scenario.isEmpty()) return true;
        if ("mobile".equals(network)) {
            for (Map.Entry<String, Set<String>> entry : checks.entrySet()) {
                if (entry.getKey().endsWith("_mobile") && (scenario.isEmpty() || entry.getValue().contains(scenario))) return true;
            }
            return false;
        }
        if (!network.isEmpty()) {
            Set<String> scenarios = checks.get(network);
            return scenarios != null && (scenario.isEmpty() || scenarios.contains(scenario));
        }
        for (Set<String> scenarios : checks.values()) if (scenarios.contains(scenario)) return true;
        return false;
    }
}
