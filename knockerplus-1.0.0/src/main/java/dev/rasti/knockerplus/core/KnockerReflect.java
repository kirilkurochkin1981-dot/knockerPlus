package dev.rasti.knockerplus.core;

import com.theneru.knocker.entity.KnockerHelp;

import java.lang.reflect.Field;

/** KnockerHelp.Job is package-private in AI Knocker, so its state is read reflectively. */
final class KnockerReflect {
    private static Field jobField;

    private KnockerReflect() {}

    /** NONE / MINE / FISH / COOK, or UNKNOWN when reflection fails. */
    static String jobName(KnockerHelp help) {
        try {
            if (jobField == null) {
                jobField = KnockerHelp.class.getDeclaredField("job");
                jobField.setAccessible(true);
            }
            Object v = jobField.get(help);
            return v instanceof Enum<?> e ? e.name() : "NONE";
        } catch (Throwable t) {
            return "UNKNOWN";
        }
    }
}
