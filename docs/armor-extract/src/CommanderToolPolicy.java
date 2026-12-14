package io.github.mangi.eta.agent.armor;

import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import p000.pd0;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class CommanderToolPolicy {
    public static final int $stable = 0;
    public static final CommanderToolPolicy INSTANCE = new CommanderToolPolicy();
    private static final Set<String> ALLOWED_TOOLS = pd0.m6640E1(new String[]{"subagent", "subagent_profile", "conversation_history", "memory_get", "memory_write", "skills_list", "skills_read", "skills_read_resource", "get_current_context"});

    private CommanderToolPolicy() {
    }

    public final boolean allows(String str) {
        str.getClass();
        return ALLOWED_TOOLS.contains(str);
    }

    public final JSONArray filter(JSONArray jSONArray) {
        jSONArray.getClass();
        JSONArray jSONArray2 = new JSONArray();
        int length = jSONArray.length();
        for (int i = 0; i < length; i++) {
            JSONObject jSONObjectOptJSONObject = jSONArray.optJSONObject(i);
            if (jSONObjectOptJSONObject != null) {
                JSONObject jSONObjectOptJSONObject2 = jSONObjectOptJSONObject.optJSONObject("function");
                String strOptString = jSONObjectOptJSONObject2 != null ? jSONObjectOptJSONObject2.optString("name") : null;
                if (strOptString == null) {
                    strOptString = "";
                }
                if (ALLOWED_TOOLS.contains(strOptString)) {
                    jSONArray2.put(jSONObjectOptJSONObject);
                }
            }
        }
        return jSONArray2;
    }

    public final Set<String> getALLOWED_TOOLS() {
        return ALLOWED_TOOLS;
    }
}
