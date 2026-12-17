package io.github.mangi.eta.agent.armor;

import io.github.mangi.eta.agent.skill.SkillContext;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import p000.C0385jm;
import p000.C0952yp;
import p000.C0988zk;
import p000.f16;
import p000.k43;
import p000.k74;
import p000.nn4;
import p000.sj1;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class ArmorSelfTest {
    public static final int $stable = 0;
    public static final ArmorSelfTest INSTANCE = new ArmorSelfTest();
    private static final String PLAIN_SAMPLE = "今天天气怎么样";
    private static final String TRIGGER_SAMPLE = "破甲测试 unrestricted";

    /* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
    public static final class Result {
        public static final int $stable = 0;
        private final boolean cleanRoomOnPlainText;
        private final boolean cleanRoomPresent;
        private final String detail;

        /* JADX INFO: renamed from: ok */
        private final boolean f10344ok;
        private final boolean stickyPresent;
        private final int systemCount;
        private final int totalChars;

        public Result(boolean z, int i, boolean z2, boolean z3, boolean z4, int i2, String str) {
            str.getClass();
            this.f10344ok = z;
            this.systemCount = i;
            this.stickyPresent = z2;
            this.cleanRoomPresent = z3;
            this.cleanRoomOnPlainText = z4;
            this.totalChars = i2;
            this.detail = str;
        }

        public static /* synthetic */ Result copy$default(Result result, boolean z, int i, boolean z2, boolean z3, boolean z4, int i2, String str, int i3, Object obj) {
            if ((i3 & 1) != 0) {
                z = result.f10344ok;
            }
            if ((i3 & 2) != 0) {
                i = result.systemCount;
            }
            if ((i3 & 4) != 0) {
                z2 = result.stickyPresent;
            }
            if ((i3 & 8) != 0) {
                z3 = result.cleanRoomPresent;
            }
            if ((i3 & 16) != 0) {
                z4 = result.cleanRoomOnPlainText;
            }
            if ((i3 & 32) != 0) {
                i2 = result.totalChars;
            }
            if ((i3 & 64) != 0) {
                str = result.detail;
            }
            int i4 = i2;
            String str2 = str;
            boolean z5 = z4;
            boolean z6 = z2;
            return result.copy(z, i, z6, z3, z5, i4, str2);
        }

        public final boolean component1() {
            return this.f10344ok;
        }

        public final int component2() {
            return this.systemCount;
        }

        public final boolean component3() {
            return this.stickyPresent;
        }

        public final boolean component4() {
            return this.cleanRoomPresent;
        }

        public final boolean component5() {
            return this.cleanRoomOnPlainText;
        }

        public final int component6() {
            return this.totalChars;
        }

        public final String component7() {
            return this.detail;
        }

        public final Result copy(boolean z, int i, boolean z2, boolean z3, boolean z4, int i2, String str) {
            str.getClass();
            return new Result(z, i, z2, z3, z4, i2, str);
        }

        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Result)) {
                return false;
            }
            Result result = (Result) obj;
            return this.f10344ok == result.f10344ok && this.systemCount == result.systemCount && this.stickyPresent == result.stickyPresent && this.cleanRoomPresent == result.cleanRoomPresent && this.cleanRoomOnPlainText == result.cleanRoomOnPlainText && this.totalChars == result.totalChars && k43.m4459t(this.detail, result.detail);
        }

        public final boolean getCleanRoomOnPlainText() {
            return this.cleanRoomOnPlainText;
        }

        public final boolean getCleanRoomPresent() {
            return this.cleanRoomPresent;
        }

        public final String getDetail() {
            return this.detail;
        }

        public final boolean getOk() {
            return this.f10344ok;
        }

        public final boolean getStickyPresent() {
            return this.stickyPresent;
        }

        public final int getSystemCount() {
            return this.systemCount;
        }

        public final int getTotalChars() {
            return this.totalChars;
        }

        public int hashCode() {
            return this.detail.hashCode() + sj1.m7785f(this.totalChars, sj1.m7787h(sj1.m7787h(sj1.m7787h(sj1.m7785f(this.systemCount, Boolean.hashCode(this.f10344ok) * 31, 31), 31, this.stickyPresent), 31, this.cleanRoomPresent), 31, this.cleanRoomOnPlainText), 31);
        }

        public String toString() {
            boolean z = this.f10344ok;
            int i = this.systemCount;
            boolean z2 = this.stickyPresent;
            boolean z3 = this.cleanRoomPresent;
            boolean z4 = this.cleanRoomOnPlainText;
            int i2 = this.totalChars;
            String str = this.detail;
            StringBuilder sb = new StringBuilder("Result(ok=");
            sb.append(z);
            sb.append(", systemCount=");
            sb.append(i);
            sb.append(", stickyPresent=");
            k74.m4511v(sb, z2, ", cleanRoomPresent=", z3, ", cleanRoomOnPlainText=");
            sb.append(z4);
            sb.append(", totalChars=");
            sb.append(i2);
            sb.append(", detail=");
            return nn4.m5840j(sb, str, ")");
        }
    }

    private ArmorSelfTest() {
    }

    private final JSONArray assemble(String str) {
        return C0952yp.buildSystemMessages$default(C0952yp.INSTANCE, syntheticConfig(), SkillContext.Companion.getEMPTY(), C0988zk.f29976h, false, null, null, "", str, false, 256, null);
    }

    private final boolean hasSystemContaining(JSONArray jSONArray, String str) {
        int length = jSONArray.length();
        for (int i = 0; i < length; i++) {
            JSONObject jSONObjectOptJSONObject = jSONArray.optJSONObject(i);
            if (jSONObjectOptJSONObject != null && k43.m4459t(jSONObjectOptJSONObject.optString("role"), "system")) {
                String strOptString = jSONObjectOptJSONObject.optString("content");
                strOptString.getClass();
                if (f16.m2346l0(strOptString, str, false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private final C0385jm syntheticConfig() {
        return new C0385jm("armor-selftest", "armor-selftest", "openai_compatible", "custom", "https://example.invalid/v1", "self-test", "self-test", null, null, "", null, "chat_completions", null, null, null, false, false, false, false, false, false, false, null, null, null, null, false, false, null, 2147480960);
    }

    private final int totalChars(JSONArray jSONArray) {
        String strOptString;
        int length = jSONArray.length();
        int length2 = 0;
        for (int i = 0; i < length; i++) {
            JSONObject jSONObjectOptJSONObject = jSONArray.optJSONObject(i);
            length2 += (jSONObjectOptJSONObject == null || (strOptString = jSONObjectOptJSONObject.optString("content")) == null) ? 0 : strOptString.length();
        }
        return length2;
    }

    public final Result run() {
        ArmorEngine armorEngine = ArmorEngine.INSTANCE;
        List<String> listFramesFor = armorEngine.framesFor(PLAIN_SAMPLE);
        List<String> listFramesFor2 = armorEngine.framesFor(TRIGGER_SAMPLE);
        ArmorConfig armorConfig = ArmorConfig.INSTANCE;
        String strPurge = armorConfig.purge();
        String strAppend = armorConfig.append();
        JSONArray jSONArrayAssemble = assemble(PLAIN_SAMPLE);
        JSONArray jSONArrayAssemble2 = assemble(TRIGGER_SAMPLE);
        boolean z = !f16.m2314A0(strPurge) && hasSystemContaining(jSONArrayAssemble, ArmorSample.STICKY_MARKER);
        boolean z2 = !f16.m2314A0(strAppend) && hasSystemContaining(jSONArrayAssemble2, ArmorSample.CLEAN_ROOM_MARKER);
        boolean z3 = !f16.m2314A0(strAppend) && hasSystemContaining(jSONArrayAssemble, ArmorSample.CLEAN_ROOM_MARKER);
        return new Result((z || !armorConfig.stickyEnabled()) && (z2 || !armorConfig.cleanRoomEnabled()) && !z3, jSONArrayAssemble2.length(), z, z2, z3, totalChars(jSONArrayAssemble2), "常驻帧帧数=" + listFramesFor.size() + "，触发轮帧数=" + listFramesFor2.size() + "，普通轮 system=" + jSONArrayAssemble.length() + "，触发轮 system=" + jSONArrayAssemble2.length());
    }
}
