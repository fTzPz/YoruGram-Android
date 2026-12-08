package app.arigram.vpn;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Strict safe preferences only. Native editors preserve fields they do not implement. */
final class CloudDocument {
    static final long MAX_REVISION = 9007199254740990L;
    static final class Preferences {
        final String theme, accent, textSize;
        final boolean compact, reduceMotion;
        final List<String> favorites;

        Preferences(String theme, String accent, String textSize, boolean compact, boolean reduceMotion, List<String> favorites) throws IOException {
            this.theme = choice(theme, "system", "light", "dark", "amoled");
            this.accent = choice(accent, "violet", "blue", "teal", "rose");
            this.textSize = choice(textSize, "normal", "large", "larger");
            this.compact = compact; this.reduceMotion = reduceMotion;
            this.favorites = ids(favorites);
        }
        Preferences edit(String theme, List<String> favorites) throws IOException {
            return new Preferences(theme, accent, textSize, compact, reduceMotion, favorites);
        }
        JsonObject json() {
            JsonObject value = new JsonObject();
            value.addProperty("theme", theme); value.addProperty("accent", accent);
            value.addProperty("text_size", textSize); value.addProperty("compact", compact);
            value.addProperty("reduce_motion", reduceMotion);
            JsonArray list = new JsonArray(); favorites.forEach(list::add); value.add("favorite_node_ids", list);
            return value;
        }
        static Preferences parse(Object input) throws IOException {
            if (!(input instanceof Map)) throw new IOException();
            Map<?, ?> value = (Map<?, ?>) input;
            if (!value.keySet().equals(java.util.Set.of("theme", "accent", "text_size", "compact", "reduce_motion", "favorite_node_ids"))) throw new IOException();
            if (!(value.get("theme") instanceof String) || !(value.get("accent") instanceof String)
                    || !(value.get("text_size") instanceof String) || !(value.get("compact") instanceof Boolean)
                    || !(value.get("reduce_motion") instanceof Boolean)) throw new IOException();
            return new Preferences((String) value.get("theme"), (String) value.get("accent"), (String) value.get("text_size"),
                    (Boolean) value.get("compact"), (Boolean) value.get("reduce_motion"), ids(value.get("favorite_node_ids")));
        }
    }
    final long revision;
    final boolean enabled;
    final Preferences preferences;
    final List<String> available;
    final Long updatedAt;

    private CloudDocument(long revision, boolean enabled, Preferences prefs, List<String> available, Long updatedAt) {
        this.revision = revision; this.enabled = enabled; preferences = prefs; this.available = available; this.updatedAt = updatedAt;
    }
    static Preferences defaults() {
        try { return new Preferences("system", "violet", "normal", false, false, List.of()); }
        catch (IOException e) { throw new IllegalStateException(); }
    }
    static CloudDocument parse(String text, List<String> fallbackNodes) throws IOException {
        Map<String, Object> value = CloudJson.object(text);
        java.util.Set<String> fields = new java.util.HashSet<>(java.util.Set.of("schema_version", "revision", "enabled", "preferences", "updated_at"));
        if (value.containsKey("available_node_ids")) fields.add("available_node_ids");
        if (!value.keySet().equals(fields)) throw new IOException();
        if (!Long.valueOf(1).equals(value.get("schema_version")) || !(value.get("revision") instanceof Long)
                || !(value.get("enabled") instanceof Boolean) || !value.containsKey("preferences") || !value.containsKey("updated_at")) throw new IOException();
        long revision = (Long) value.get("revision");
        if (revision < 0 || revision > MAX_REVISION) throw new IOException();
        boolean enabled = (Boolean) value.get("enabled");
        Preferences prefs = value.get("preferences") == null ? null : Preferences.parse(value.get("preferences"));
        if (enabled && prefs == null) throw new IOException();
        Object updated = value.get("updated_at");
        if (updated != null && (!(updated instanceof Long) || (Long) updated < 0)) throw new IOException();
        return new CloudDocument(revision, enabled, prefs,
                value.containsKey("available_node_ids") ? ids(value.get("available_node_ids"), 2000) : ids(fallbackNodes, 2000), (Long) updated);
    }
    JsonObject json() {
        JsonObject value = new JsonObject(); value.addProperty("schema_version", 1); value.addProperty("revision", revision);
        value.addProperty("enabled", enabled); value.add("preferences", preferences == null ? null : preferences.json());
        value.addProperty("updated_at", updatedAt); JsonArray nodes = new JsonArray(); available.forEach(nodes::add);
        value.add("available_node_ids", nodes); return value;
    }
    static String choice(String value, String... allowed) throws IOException {
        for (String item : allowed) if (item.equals(value)) return value;
        throw new IOException();
    }
    static List<String> ids(Object input) throws IOException {
        return ids(input, 100);
    }
    private static List<String> ids(Object input, int maximum) throws IOException {
        if (!(input instanceof List) || ((List<?>) input).size() > maximum) throw new IOException();
        TreeSet<String> unique = new TreeSet<>();
        for (Object value : (List<?>) input) {
            if (!(value instanceof String) || !((String) value).matches("[a-z0-9][a-z0-9-]{0,31}") || !unique.add((String) value)) throw new IOException();
        }
        return Collections.unmodifiableList(new ArrayList<>(unique));
    }

    /** A conflict updates only the remote candidate. The original draft/revision remain intact. */
    static final class Editor {
        CloudDocument remote;
        Preferences draft = defaults();
        long revision;
        boolean dirty, conflict, consent;
        void receive(CloudDocument value) {
            remote = value;
            if (dirty) {
                conflict = revision != value.revision;
                if (!value.enabled) consent = false;
            } else acceptRemote();
        }
        void edit(String theme, List<String> favorites, boolean consent) throws IOException {
            draft = draft.edit(theme, favorites); dirty = true; this.consent = consent;
        }
        void acceptRemote() {
            if (remote == null) return;
            draft = remote.preferences == null ? defaults() : remote.preferences;
            revision = remote.revision; dirty = false; conflict = false; consent = remote.enabled;
        }
        void rebaseDraft() { if (remote != null) { revision = remote.revision; conflict = false; } }
        JsonObject saveBody() throws IOException {
            if (remote == null || !consent || conflict) throw new IOException();
            JsonObject value = new JsonObject(); value.addProperty("revision", revision); value.addProperty("consent", true);
            value.add("preferences", draft.json()); return value;
        }
        void saved(CloudDocument value) { dirty = false; receive(value); }
    }
}
