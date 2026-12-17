package io.github.mangi.eta.agent.armor;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import p000.ci2;
import p000.f16;
import p000.f25;
import p000.jz1;
import p000.k32;
import p000.ua0;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class ArmorConfig {
    public static final int $stable = 0;
    public static final int DEFAULT_RETRY_LIMIT = 5;
    private static final String KEY_APPEND = "agent_armor_append_md";
    private static final String KEY_CLEANROOM_ON = "agent_armor_cleanroom_on";
    private static final String KEY_PURGE = "agent_armor_purge_md";
    private static final String KEY_RETRY_LIMIT = "agent_armor_retry_limit";
    private static final String KEY_RETRY_ON = "agent_armor_retry_on";
    private static final String KEY_STICKY_ON = "agent_armor_sticky_on";
    private static final String KEY_TRIGGERS = "agent_armor_triggers_txt";
    public static final int MAX_RETRY_LIMIT = 10;
    private static volatile SharedPreferences prefs;
    private static volatile Boolean sessionOverride;
    public static final ArmorConfig INSTANCE = new ArmorConfig();
    private static final HashMap<String, String> textCache = new HashMap<>(4);
    private static final Object textCacheLock = new Object();

    private ArmorConfig() {
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static final String append$lambda$0() {
        SharedPreferences sharedPreferencesM3660p = INSTANCE.m3660p();
        if (sharedPreferencesM3660p != null) {
            String string = sharedPreferencesM3660p.getString(KEY_APPEND, null);
            if (string != null) {
                String str = f16.m2314A0(string) ? null : string;
                if (str != null) {
                    return str;
                }
            }
        }
        return ArmorPrompts.INSTANCE.getDEFAULT_APPEND();
    }

    private final String cachedString(String str, ci2 ci2Var) {
        String str2;
        Object objM4273k;
        synchronized (textCacheLock) {
            str2 = textCache.get(str);
            if (str2 == null) {
                try {
                    objM4273k = (String) ci2Var.mo29a();
                } catch (Throwable th) {
                    objM4273k = jz1.m4273k(th);
                }
                if (objM4273k instanceof f25) {
                    objM4273k = "";
                }
                textCache.put(str, (String) objM4273k);
                str2 = (String) objM4273k;
            }
        }
        return str2;
    }

    /* JADX INFO: renamed from: p */
    private final SharedPreferences m3660p() {
        return prefs;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static final String purge$lambda$0() {
        SharedPreferences sharedPreferencesM3660p = INSTANCE.m3660p();
        if (sharedPreferencesM3660p != null) {
            String string = sharedPreferencesM3660p.getString(KEY_PURGE, null);
            if (string != null) {
                String str = f16.m2314A0(string) ? null : string;
                if (str != null) {
                    return str;
                }
            }
        }
        return ArmorPrompts.INSTANCE.getDEFAULT_PURGE();
    }

    private final boolean put(String str, String str2) {
        SharedPreferences.Editor editorEdit;
        Object objM4273k;
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p == null || (editorEdit = sharedPreferencesM3660p.edit()) == null) {
            return false;
        }
        editorEdit.putString(str, str2);
        try {
            objM4273k = Boolean.valueOf(editorEdit.commit());
        } catch (Throwable th) {
            objM4273k = jz1.m4273k(th);
        }
        Object obj = Boolean.FALSE;
        if (objM4273k instanceof f25) {
            objM4273k = obj;
        }
        return ((Boolean) objM4273k).booleanValue();
    }

    private final boolean putBoolean(String str, boolean z) {
        SharedPreferences.Editor editorEdit;
        Object objM4273k;
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p == null || (editorEdit = sharedPreferencesM3660p.edit()) == null) {
            return false;
        }
        editorEdit.putBoolean(str, z);
        try {
            objM4273k = Boolean.valueOf(editorEdit.commit());
        } catch (Throwable th) {
            objM4273k = jz1.m4273k(th);
        }
        Object obj = Boolean.FALSE;
        if (objM4273k instanceof f25) {
            objM4273k = obj;
        }
        return ((Boolean) objM4273k).booleanValue();
    }

    private final void putCached(String str, String str2) {
        synchronized (textCacheLock) {
            textCache.put(str, str2);
        }
    }

    private final boolean putInt(String str, int i) {
        SharedPreferences.Editor editorEdit;
        Object objM4273k;
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p == null || (editorEdit = sharedPreferencesM3660p.edit()) == null) {
            return false;
        }
        editorEdit.putInt(str, i);
        try {
            objM4273k = Boolean.valueOf(editorEdit.commit());
        } catch (Throwable th) {
            objM4273k = jz1.m4273k(th);
        }
        Object obj = Boolean.FALSE;
        if (objM4273k instanceof f25) {
            objM4273k = obj;
        }
        return ((Boolean) objM4273k).booleanValue();
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static final String triggers$lambda$0() {
        SharedPreferences sharedPreferencesM3660p = INSTANCE.m3660p();
        if (sharedPreferencesM3660p != null) {
            String string = sharedPreferencesM3660p.getString(KEY_TRIGGERS, null);
            if (string != null) {
                String str = f16.m2314A0(string) ? null : string;
                if (str != null) {
                    return str;
                }
            }
        }
        return ArmorPrompts.INSTANCE.getDEFAULT_TRIGGERS();
    }

    public final String append() {
        return cachedString(KEY_APPEND, new ua0((byte) 10));
    }

    public final boolean cleanRoomEnabled() {
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p != null) {
            return sharedPreferencesM3660p.getBoolean(KEY_CLEANROOM_ON, true);
        }
        return true;
    }

    public final boolean effectivelyEnabled() {
        Boolean bool = sessionOverride;
        if (bool != null) {
            return bool.booleanValue();
        }
        return stickyEnabled() || cleanRoomEnabled();
    }

    public final void init(Context context) {
        context.getClass();
        if (prefs == null) {
            synchronized (this) {
                if (prefs == null) {
                    prefs = context.getApplicationContext().getSharedPreferences("eta_agent_preferences", 0);
                }
            }
        }
    }

    public final String purge() {
        return cachedString(KEY_PURGE, new ua0((byte) 11));
    }

    public final boolean resetAllText() {
        SharedPreferences.Editor editorEdit;
        Object objM4273k;
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p == null || (editorEdit = sharedPreferencesM3660p.edit()) == null) {
            return false;
        }
        editorEdit.remove(KEY_PURGE).remove(KEY_APPEND).remove(KEY_TRIGGERS);
        try {
            objM4273k = Boolean.valueOf(editorEdit.commit());
        } catch (Throwable th) {
            objM4273k = jz1.m4273k(th);
        }
        Object obj = Boolean.FALSE;
        if (objM4273k instanceof f25) {
            objM4273k = obj;
        }
        boolean zBooleanValue = ((Boolean) objM4273k).booleanValue();
        if (zBooleanValue) {
            synchronized (textCacheLock) {
                textCache.clear();
            }
        }
        return zBooleanValue;
    }

    public final boolean retryEnabled() {
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p != null) {
            return sharedPreferencesM3660p.getBoolean(KEY_RETRY_ON, true);
        }
        return true;
    }

    public final int retryLimit() {
        SharedPreferences sharedPreferencesM3660p = m3660p();
        return k32.m4408s(sharedPreferencesM3660p != null ? sharedPreferencesM3660p.getInt(KEY_RETRY_LIMIT, 5) : 5, 0, 10);
    }

    public final Boolean sessionOverride() {
        return sessionOverride;
    }

    public final boolean setAppend(String str) {
        str.getClass();
        boolean zPut = put(KEY_APPEND, str);
        if (zPut) {
            INSTANCE.putCached(KEY_APPEND, str);
        }
        return zPut;
    }

    public final boolean setCleanRoomEnabled(boolean z) {
        return putBoolean(KEY_CLEANROOM_ON, z);
    }

    public final boolean setPurge(String str) {
        str.getClass();
        boolean zPut = put(KEY_PURGE, str);
        if (zPut) {
            INSTANCE.putCached(KEY_PURGE, str);
        }
        return zPut;
    }

    public final boolean setRetryEnabled(boolean z) {
        return putBoolean(KEY_RETRY_ON, z);
    }

    public final boolean setRetryLimit(int i) {
        return putInt(KEY_RETRY_LIMIT, k32.m4408s(i, 0, 10));
    }

    public final void setSessionOverride(Boolean bool) {
        sessionOverride = bool;
    }

    public final boolean setStickyEnabled(boolean z) {
        return putBoolean(KEY_STICKY_ON, z);
    }

    public final boolean setTriggers(String str) {
        str.getClass();
        boolean zPut = put(KEY_TRIGGERS, str);
        if (zPut) {
            INSTANCE.putCached(KEY_TRIGGERS, str);
        }
        return zPut;
    }

    public final boolean stickyEnabled() {
        SharedPreferences sharedPreferencesM3660p = m3660p();
        if (sharedPreferencesM3660p != null) {
            return sharedPreferencesM3660p.getBoolean(KEY_STICKY_ON, true);
        }
        return true;
    }

    public final boolean toggleSession() {
        boolean z = !effectivelyEnabled();
        sessionOverride = Boolean.valueOf(z);
        return z;
    }

    public final String triggers() {
        return cachedString(KEY_TRIGGERS, new ua0((byte) 9));
    }
}
