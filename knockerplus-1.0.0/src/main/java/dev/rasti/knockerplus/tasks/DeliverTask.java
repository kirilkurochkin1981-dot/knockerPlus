package dev.rasti.knockerplus.tasks;

import dev.rasti.knockerplus.core.Task;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

/** Walks to the owner and hands over everything carried using AI Knocker's own give-back. */
public final class DeliverTask extends Task {
    private int ticks;

    @Override public String type() { return "deliver"; }
    @Override public String describe() { return "принести вещи тебе"; }
    @Override public boolean controlsMovement() { return true; }

    @Override public void start(TaskManager m) { ticks = 0; }

    @Override
    public Status tick(TaskManager m) {
        if (m.carried().isEmpty()) {
            m.say("Мне нечего тебе отдавать.");
            return Status.DONE;
        }
        PlayerEntity owner = m.owner();
        ticks++;
        if (m.approach(owner.getPos().add(0, 0, 0), 2.2)) {
            String reply = m.help().giveBackCarried(owner);
            if (reply != null && !reply.isBlank()) m.say(reply);
            return Status.DONE;
        }
        if (ticks > 2400) {
            failReason = "не смог до тебя добраться";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }
}
