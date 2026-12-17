package io.github.mangi.eta.agent.armor;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import p000.ay0;
import p000.fb2;
import p000.jz1;
import p000.sn3;
import p000.td4;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class ArmorDiagnostics {
    public static final int $stable = 0;
    private static final String DIR = "armor";
    private static final String FILE = "report.txt";
    private static volatile File target;
    public static final ArmorDiagnostics INSTANCE = new ArmorDiagnostics();
    private static volatile boolean enabled = true;
    private static final AtomicLong builds = new AtomicLong();
    private static final AtomicLong stickies = new AtomicLong();
    private static final AtomicLong cleanRooms = new AtomicLong();
    private static final AtomicLong retries = new AtomicLong();
    private static final AtomicLong filters = new AtomicLong();
    private static final AtomicLong leaks = new AtomicLong();

    private ArmorDiagnostics() {
    }

    private final void flush() {
        File file;
        if (!enabled || (file = target) == null) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Long> entry : snapshot().entrySet()) {
                String key = entry.getKey();
                long jLongValue = entry.getValue().longValue();
                sb.append(key);
                sb.append('=');
                sb.append(jLongValue);
                sb.append('\n');
            }
            fb2.m2563c0(file, sb.toString(), ay0.f1281a);
        } catch (Throwable th) {
            jz1.m4273k(th);
        }
    }

    public final void init(File file) {
        file.getClass();
        File file2 = new File(file, DIR);
        try {
            file2.mkdirs();
        } catch (Throwable th) {
            jz1.m4273k(th);
        }
        target = new File(file2, FILE);
        flush();
    }

    public final boolean isEnabled() {
        return enabled;
    }

    public final void record(boolean z, boolean z2) {
        builds.incrementAndGet();
        if (z) {
            stickies.incrementAndGet();
        }
        if (z2) {
            cleanRooms.incrementAndGet();
        }
        flush();
    }

    public final void recordFilter() {
        filters.incrementAndGet();
        flush();
    }

    public final void recordIntentLeak() {
        leaks.incrementAndGet();
        flush();
    }

    public final void recordRetry() {
        retries.incrementAndGet();
        flush();
    }

    public final void recordSkipped(String str) {
        str.getClass();
    }

    public final void reset() {
        builds.set(0L);
        stickies.set(0L);
        cleanRooms.set(0L);
        retries.set(0L);
        filters.set(0L);
        leaks.set(0L);
        flush();
    }

    public final void setEnabled(boolean z) {
        enabled = z;
    }

    public final Map<String, Long> snapshot() {
        td4[] td4VarArr = {new td4("build", Long.valueOf(builds.get())), new td4("sticky", Long.valueOf(stickies.get())), new td4("cleanroom", Long.valueOf(cleanRooms.get())), new td4("retry", Long.valueOf(retries.get())), new td4("filter", Long.valueOf(filters.get())), new td4("leak", Long.valueOf(leaks.get()))};
        LinkedHashMap linkedHashMap = new LinkedHashMap(sn3.m7907z(6));
        sn3.m7861L(linkedHashMap, td4VarArr);
        return linkedHashMap;
    }
}
