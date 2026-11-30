package misc.json;

import java.util.LinkedHashMap;

public class JsonObject extends LinkedHashMap<String, Object> {
    public static JsonObject of(Object... pairs) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    public String toJsonString() {
        return Json.stringify(this);
    }
}
