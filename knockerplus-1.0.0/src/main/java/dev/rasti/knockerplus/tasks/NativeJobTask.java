package dev.rasti.knockerplus.tasks;

import dev.rasti.knockerplus.core.KnockerReflectAccess;
import dev.rasti.knockerplus.core.Task;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.nbt.NbtCompound;

/**
 * Starts one of AI Knocker's own jobs (mining, fishing) and finishes when the job reports NONE again.
 * The original code keeps full ownership of movement and block breaking for these jobs.
 */
public final class NativeJobTask extends Task {
    private final String command;
    private final int maxTicks;
    private final String label;
    private int ticks;
    private boolean started;

    public NativeJobTask(String command, int maxTicks, String label) {
        this.command = command;
        this.maxTicks = maxTicks;
        this.label = label;
    }

    public static NativeJobTask load(NbtCompound n) {
        return new NativeJobTask(n.getString("cmd"), n.getInt("max"), n.getString("label"));
    }

    @Override public String type() { return "native"; }
    @Override public String describe() { return label; }

    @Override
    public void save(NbtCompound n) {
        n.putString("cmd", command);
        n.putInt("max", maxTicks);
        n.putString("label", label);
    }

    @Override
    public void start(TaskManager m) {
        ticks = 0;
        started = false;
        String reply = m.internalChat(command);
        if (reply != null && !reply.isBlank()) m.say(reply);
    }

    @Override
    public Status tick(TaskManager m) {
        ticks++;
        String job = KnockerReflectAccess.jobName(m.help());
        if (job.equals("UNKNOWN")) {
            return ticks >= maxTicks ? Status.DONE : Status.RUNNING;
        }
        if (!started) {
            if (!job.equals("NONE")) started = true;
            else if (ticks > 60) {
                failReason = "не смог приступить: " + label;
                return Status.FAILED;
            }
        } else if (job.equals("NONE")) {
            return Status.DONE;
        }
        if (ticks >= maxTicks) {
            m.help().cancelJob();
            return Status.DONE;
        }
        return Status.RUNNING;
    }

    @Override
    public void cancel(TaskManager m) {
        m.help().cancelJob();
    }
}
