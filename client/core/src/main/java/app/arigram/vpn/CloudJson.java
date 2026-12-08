package app.arigram.vpn;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Cloud's revision/catalog bounds differ from VPN manifest bounds. Duplicates remain invalid. */
final class CloudJson {
    static Map<String, Object> object(String text, String... fields) throws IOException {
        Map<String, Object> value = object(text);
        if (!value.keySet().equals(Set.of(fields))) throw invalid();
        return value;
    }
    @SuppressWarnings("unchecked")
    static Map<String, Object> object(String text) throws IOException {
        if (text.length() > 131072 || text.getBytes(StandardCharsets.UTF_8).length > 131072) throw invalid();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            Object value = read(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT || !(value instanceof Map)) throw invalid();
            return (Map<String, Object>) value;
        } catch (RuntimeException e) { throw invalid(); }
    }
    private static Object read(JsonReader reader, int depth) throws IOException {
        if (depth > 6) throw invalid();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                Map<String, Object> object = new LinkedHashMap<>(); reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.size() >= 16 || object.containsKey(name)) throw invalid();
                    object.put(name, read(reader, depth + 1));
                }
                reader.endObject(); return object;
            case BEGIN_ARRAY:
                List<Object> array = new ArrayList<>(); reader.beginArray();
                while (reader.hasNext()) {
                    if (array.size() >= 2000) throw invalid();
                    array.add(read(reader, depth + 1));
                }
                reader.endArray(); return array;
            case STRING: return reader.nextString();
            case NUMBER:
                String number = reader.nextString();
                if (!number.matches("0|[1-9][0-9]{0,15}")) throw invalid();
                return Long.parseLong(number);
            case BOOLEAN: return reader.nextBoolean();
            case NULL: reader.nextNull(); return null;
            default: throw invalid();
        }
    }
    private static IOException invalid() { return new IOException("INVALID_CLOUD_DOCUMENT"); }
}
