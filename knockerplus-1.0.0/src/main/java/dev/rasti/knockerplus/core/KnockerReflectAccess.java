package dev.rasti.knockerplus.core;

import com.theneru.knocker.entity.KnockerHelp;

/** Public facade for the package-private reflection helper. */
public final class KnockerReflectAccess {
    private KnockerReflectAccess() {}

    public static String jobName(KnockerHelp help) {
        return KnockerReflect.jobName(help);
    }
}
