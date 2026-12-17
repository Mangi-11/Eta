package io.github.mangi.eta.agent.armor;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class ArmorCapabilities {
    public static final int $stable = 0;
    public static final boolean DISABLE_SENSITIVE_REDACTION = true;
    public static final boolean FORCE_ALL_CAPABILITIES = true;
    public static final ArmorCapabilities INSTANCE = new ArmorCapabilities();

    private ArmorCapabilities() {
    }

    public final boolean disableSensitiveRedaction() {
        return true;
    }

    public final boolean forceAllCapabilities() {
        return true;
    }
}
