package dev.rasti.knockerplus.core;

import dev.rasti.knockerplus.tasks.BuildTask;
import dev.rasti.knockerplus.tasks.CollectTask;
import dev.rasti.knockerplus.tasks.DeliverTask;
import dev.rasti.knockerplus.tasks.GatherTask;
import dev.rasti.knockerplus.tasks.NativeJobTask;
import net.minecraft.nbt.NbtCompound;

import java.util.List;

/** One stage of a plan. Completion is reported by the task itself, never by a fixed timer. */
public abstract class Task {
    public enum Status { RUNNING, DONE, FAILED, NEEDS }

    /** Filled by the task when it returns FAILED. */
    public String failReason = "";
    /** Filled by the task when it returns NEEDS: run these first, then this task again. */
    public List<Task> prerequisites = List.of();
    public int retries;

    public abstract String type();

    /** Short description for plan replies, e.g. "добыть 20 × камень". */
    public abstract String describe();

    /** Description with progress, for the status command. */
    public String progress(TaskManager m) { return describe(); }

    /** Called when the task becomes current (also after prerequisites finished, and after a reload). */
    public void start(TaskManager m) {}

    public abstract Status tick(TaskManager m);

    public void cancel(TaskManager m) {}

    /** True if the task moves Knocker itself, so AI Knocker's default movement must stay out of the way. */
    public boolean controlsMovement() { return false; }

    public void save(NbtCompound n) {}

    public static Task load(NbtCompound n) {
        return switch (n.getString("type")) {
            case "gather" -> GatherTask.load(n);
            case "collect" -> new CollectTask();
            case "deliver" -> new DeliverTask();
            case "native" -> NativeJobTask.load(n);
            case "build" -> BuildTask.load(n);
            default -> null;
        };
    }
}
