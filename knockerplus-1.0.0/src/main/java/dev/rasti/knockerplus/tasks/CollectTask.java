package dev.rasti.knockerplus.tasks;

import dev.rasti.knockerplus.core.Inv;
import dev.rasti.knockerplus.core.Task;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Vec3d;

import java.util.Comparator;
import java.util.List;

/** Walks to dropped item entities near Knocker or the owner and picks them up into the carried list. */
public final class CollectTask extends Task {
    private static final double RADIUS = 20.0;
    private int ticks;
    private int idle;
    private int picked;

    @Override public String type() { return "collect"; }
    @Override public String describe() { return "собрать выпавшие предметы"; }
    @Override public boolean controlsMovement() { return true; }

    @Override
    public String progress(TaskManager m) { return "собираю выпавшие предметы (подобрал " + picked + " шт.)"; }

    @Override public void start(TaskManager m) { ticks = 0; idle = 0; }

    @Override
    public Status tick(TaskManager m) {
        ticks++;
        if (ticks > 2400) return finish(m);
        if (Inv.isFull(m.carried())) {
            m.say("Руки полны.");
            return Status.DONE;
        }

        ItemEntity target = nearest(m);
        if (target == null) {
            m.knocker().getNavigation().stop();
            if (++idle >= 40) return finish(m);
            return Status.RUNNING;
        }
        idle = 0;

        if (m.approach(target.getPos(), 1.6)) {
            ItemStack stack = target.getStack();
            int total = stack.getCount();
            int left = Inv.add(m.carried(), stack.copy());
            picked += total - left;
            if (left <= 0) target.discard();
            else stack.setCount(left);
        }
        return Status.RUNNING;
    }

    private ItemEntity nearest(TaskManager m) {
        List<ItemEntity> list = m.world().getEntitiesByClass(
                ItemEntity.class,
                m.knocker().getBoundingBox().expand(RADIUS),
                it -> it.isAlive() && !it.getStack().isEmpty() && !m.knocker().isOwnDrop(it));
        Vec3d k = m.knocker().getPos();
        return list.stream().min(Comparator.comparingDouble(it -> it.getPos().squaredDistanceTo(k))).orElse(null);
    }

    private Status finish(TaskManager m) {
        m.say(picked > 0 ? "Подобрал " + picked + " шт." : "Ничего не нашёл поблизости.");
        return Status.DONE;
    }
}
