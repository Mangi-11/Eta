package io.github.mangi.eta.agent.armor;

import p000.C0385jm;
import p000.f16;
import p000.k43;
import p000.nd1;
import p000.nn4;
import p000.od1;
import p000.on4;
import p000.sj1;
import p000.wn1;

/* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
/* JADX INFO: loaded from: /workspace/mod400/classes.dex */
public final class CommanderModelResolver {
    public static final int $stable = 0;
    public static final CommanderModelResolver INSTANCE = new CommanderModelResolver();

    /* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
    public static final class Resolution {
        public static final int $stable = C0385jm.f11566F;
        private final C0385jm config;
        private final String label;
        private final boolean overridden;

        public Resolution(C0385jm c0385jm, boolean z, String str) {
            c0385jm.getClass();
            str.getClass();
            this.config = c0385jm;
            this.overridden = z;
            this.label = str;
        }

        public static /* synthetic */ Resolution copy$default(Resolution resolution, C0385jm c0385jm, boolean z, String str, int i, Object obj) {
            if ((i & 1) != 0) {
                c0385jm = resolution.config;
            }
            if ((i & 2) != 0) {
                z = resolution.overridden;
            }
            if ((i & 4) != 0) {
                str = resolution.label;
            }
            return resolution.copy(c0385jm, z, str);
        }

        public final C0385jm component1() {
            return this.config;
        }

        public final boolean component2() {
            return this.overridden;
        }

        public final String component3() {
            return this.label;
        }

        public final Resolution copy(C0385jm c0385jm, boolean z, String str) {
            c0385jm.getClass();
            str.getClass();
            return new Resolution(c0385jm, z, str);
        }

        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Resolution)) {
                return false;
            }
            Resolution resolution = (Resolution) obj;
            return k43.m4459t(this.config, resolution.config) && this.overridden == resolution.overridden && k43.m4459t(this.label, resolution.label);
        }

        public final C0385jm getConfig() {
            return this.config;
        }

        public final String getLabel() {
            return this.label;
        }

        public final boolean getOverridden() {
            return this.overridden;
        }

        public int hashCode() {
            return this.label.hashCode() + sj1.m7787h(this.config.hashCode() * 31, 31, this.overridden);
        }

        public String toString() {
            C0385jm c0385jm = this.config;
            boolean z = this.overridden;
            String str = this.label;
            StringBuilder sb = new StringBuilder("Resolution(config=");
            sb.append(c0385jm);
            sb.append(", overridden=");
            sb.append(z);
            sb.append(", label=");
            return nn4.m5840j(sb, str, ")");
        }
    }

    /* JADX INFO: renamed from: io.github.mangi.eta.agent.armor.CommanderModelResolver$resolve$1 */
    /* JADX INFO: compiled from: r8-map-id-f374018f77ef15b25887fe60b6abbf80cd47de8bf5fbe53d37ac73a5f6e4decf */
    @wn1(m9212c = "io.github.mangi.eta.agent.armor.CommanderModelResolver", m9213f = "CommanderModelResolver.kt", m9214l = {44, 56, 57}, m9215m = "resolve", m9216v = on4.FLOAT_FIELD_NUMBER)
    static final class C03301 extends od1 {
        Object L$0;
        Object L$1;
        Object L$2;
        Object L$3;
        int label;
        /* synthetic */ Object result;

        public C03301(nd1 nd1Var) {
            super(nd1Var);
        }

        @Override // p000.ei0
        public final Object invokeSuspend(Object obj) {
            this.result = obj;
            this.label |= Integer.MIN_VALUE;
            return CommanderModelResolver.this.resolve(null, this);
        }
    }

    private CommanderModelResolver() {
    }

    private final C0385jm applyCommanderShape(C0385jm c0385jm, C0385jm c0385jm2) {
        boolean z = c0385jm2.f11590r;
        boolean z2 = c0385jm2.f11591s;
        boolean z3 = c0385jm2.f11592t;
        boolean z4 = c0385jm2.f11593u;
        boolean z5 = c0385jm2.f11594v;
        boolean z6 = c0385jm2.f11570C;
        Integer num = c0385jm.f11581i;
        if (num == null) {
            num = c0385jm2.f11581i;
        }
        return C0385jm.m4091a(c0385jm, null, null, num, null, false, z, z2, z3, z4, z5, false, null, null, null, z6, true, 1338048255);
    }

    private static final String resolve$lambda$4$0(Throwable th) {
        return "Commander model unavailable, falling back to conversation model: type=".concat(th.getClass().getSimpleName());
    }

    /* JADX WARN: Code duplicated, block: B:53:0x00cf  */
    /* JADX WARN: Code duplicated, block: B:56:0x00d8 A[Catch: all -> 0x00eb, TryCatch #1 {all -> 0x00eb, blocks: (B:14:0x003b, B:54:0x00d0, B:56:0x00d8, B:57:0x00e3, B:58:0x00ea), top: B:88:0x003b }] */
    /* JADX WARN: Code duplicated, block: B:57:0x00e3 A[Catch: all -> 0x00eb, TryCatch #1 {all -> 0x00eb, blocks: (B:14:0x003b, B:54:0x00d0, B:56:0x00d8, B:57:0x00e3, B:58:0x00ea), top: B:88:0x003b }] */
    /* JADX WARN: Code duplicated, block: B:68:0x00fd  */
    /* JADX WARN: Code duplicated, block: B:70:0x010c  */
    /* JADX WARN: Code duplicated, block: B:73:0x0117  */
    /* JADX WARN: Code duplicated, block: B:76:0x011c  */
    /* JADX WARN: Code duplicated, block: B:78:0x0124  */
    /* JADX WARN: Code duplicated, block: B:7:0x0013  */
    /* JADX WARN: Code duplicated, block: B:81:0x012c  */
    /* JADX WARN: Code duplicated, block: B:83:0x0138  */
    /* JADX WARN: Code restructure failed: missing block: B:26:0x0078, code lost:
    
        if (r12 != r1) goto L27;
     */
    /*
        Code decompiled incorrectly, please refer to instructions dump.
        To view partially-correct add '--show-bad-code' argument
    */
    public final java.lang.Object resolve(p000.C0385jm r11, p000.nd1 r12) {
        /*
            Method dump skipped, instruction units count: 320
            To view this dump add '--comments-level debug' option
        */
        throw new UnsupportedOperationException("Method not decompiled: io.github.mangi.eta.agent.armor.CommanderModelResolver.resolve(jm, nd1):java.lang.Object");
    }

    public final boolean sameAsPrimary(String str, String str2) {
        if (str == null) {
            return true;
        }
        if (f16.m2314A0(str)) {
            str = null;
        }
        if (str != null) {
            return str.equals(str2);
        }
        return true;
    }
}
