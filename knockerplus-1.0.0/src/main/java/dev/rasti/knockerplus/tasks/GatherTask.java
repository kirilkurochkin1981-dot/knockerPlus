package dev.rasti.knockerplus.tasks;

import dev.rasti.knockerplus.core.Inv;
import dev.rasti.knockerplus.core.Resource;
import dev.rasti.knockerplus.core.Task;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the nearest reachable block of a resource, walks to it, breaks it and stores the drops
 * in AI Knocker's carried list until the requested amount is reached.
 */
public final class GatherTask extends Task {
    private final Resource res;
    private final int count;
    private final boolean absolute;
    private int baseline = -1;

    private BlockPos target;
    private BlockPos stand;
    private int progress;
    private int needed;
    private int scanCooldown;
    private int emptyScans;
    private boolean full;
    private final Set<Long> bad = new HashSet<>();

    public GatherTask(Resource res, int count, boolean absolute) {
        this.res = res;
        this.count = count;
        this.absolute = absolute;
    }

    public static GatherTask load(NbtCompound n) {
        Resource r = Resource.byName(n.getString("res"));
        if (r == null) return null;
        GatherTask t = new GatherTask(r, n.getInt("count"), n.getBoolean("abs"));
        t.baseline = n.getInt("base");
        return t;
    }

    @Override public String type() { return "gather"; }
    @Override public boolean controlsMovement() { return true; }

    @Override
    public String describe() {
        return (absolute ? "иметь при себе " : "добыть ") + count + " × " + res.title;
    }

    @Override
    public String progress(TaskManager m) {
        return "добываю " + res.title + " (" + have(m) + "/" + goal() + ")";
    }

    @Override
    public void save(NbtCompound n) {
        n.putString("res", res.name());
        n.putInt("count", count);
        n.putBoolean("abs", absolute);
        n.putInt("base", baseline);
    }

    @Override
    public void start(TaskManager m) {
        if (baseline < 0) baseline = absolute ? 0 : Inv.count(m.carried(), res.item);
        clearTarget(m);
        emptyScans = 0;
        scanCooldown = 0;
        full = false;
        bad.clear();
    }

    private int goal() { return absolute ? count : baseline + count; }

    private int have(TaskManager m) { return Inv.count(m.carried(), res.item); }

    @Override
    public void cancel(TaskManager m) { clearTarget(m); }

    private void clearTarget(TaskManager m) {
        if (target != null && m.world() != null) {
            m.world().setBlockBreakingInfo(m.knocker().getId(), target, -1);
        }
        target = null;
        stand = null;
        progress = 0;
    }

    @Override
    public Status tick(TaskManager m) {
        ServerWorld w = m.world();
        if (have(m) >= goal()) {
            clearTarget(m);
            m.say("Добыл: " + res.title + ", " + Math.min(have(m) - (absolute ? 0 : baseline), 9999) + " шт.");
            return Status.DONE;
        }
        if (full) {
            failReason = "руки полны";
            clearTarget(m);
            return Status.FAILED;
        }

        if (target != null && !res.block.test(w.getBlockState(target))) clearTarget(m);

        if (target == null) {
            if (scanCooldown > 0) { scanCooldown--; return Status.RUNNING; }
            BlockPos center = emptyScans % 2 == 0 ? m.knocker().getBlockPos() : m.owner().getBlockPos();
            int radius = 24 + 12 * Math.min(emptyScans / 2, 2);
            if (!pick(m, center, radius)) {
                emptyScans++;
                scanCooldown = 30;
                if (emptyScans >= 6) {
                    failReason = "не нашёл поблизости: " + res.title;
                    return Status.FAILED;
                }
            } else {
                emptyScans = 0;
            }
            return Status.RUNNING;
        }

        if (!m.approach(Vec3d.ofBottomCenter(stand), 1.1)) {
            if (++progress > 900) { bad.add(target.asLong()); clearTarget(m); } // gave up on this block
            return Status.RUNNING;
        }

        // at the standing spot: break the block
        if (needed == 0) {
            float hardness = w.getBlockState(target).getHardness(w, target);
            needed = Math.max(8, Math.min(100, Math.round(Math.max(hardness, 0f) * 10f)));
            progress = 0;
        }
        Vec3d c = Vec3d.ofCenter(target);
        m.knocker().getLookControl().lookAt(c.x, c.y, c.z);
        progress++;
        if (progress % 6 == 1) m.knocker().swingHand(Hand.MAIN_HAND);
        w.setBlockBreakingInfo(m.knocker().getId(), target, Math.min(9, progress * 10 / needed));
        if (progress >= needed) harvest(m, w);
        return Status.RUNNING;
    }

    private void harvest(TaskManager m, ServerWorld w) {
        BlockState st = w.getBlockState(target);
        BlockPos pos = target;
        w.setBlockBreakingInfo(m.knocker().getId(), pos, -1);
        needed = 0;
        progress = 0;
        target = null;
        stand = null;
        if (!res.block.test(st)) return;

        BlockEntity be = w.getBlockEntity(pos);
        List<ItemStack> drops = Block.getDroppedStacks(st, w, pos, be);
        w.breakBlock(pos, false, m.knocker());
        for (ItemStack d : drops) {
            int left = Inv.add(m.carried(), d);
            if (left > 0) {
                Block.dropStack(w, pos, d.copyWithCount(left));
                full = true;
            }
        }
    }

    /** Chooses a target block and a standing cell for it. Returns false when nothing suitable is in range. */
    private boolean pick(TaskManager m, BlockPos center, int radius) {
        ServerWorld w = m.world();
        List<BlockPos> candidates = new ArrayList<>();
        int minY = Math.max(w.getBottomY(), center.getY() - 12);
        int maxY = Math.min(w.getTopY() - 1, center.getY() + 10);
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = center.getX() - radius; x <= center.getX() + radius; x++) {
            for (int z = center.getZ() - radius; z <= center.getZ() + radius; z++) {
                if (!w.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) continue;
                for (int y = minY; y <= maxY; y++) {
                    p.set(x, y, z);
                    if (!res.block.test(w.getBlockState(p))) continue;
                    if (bad.contains(p.asLong())) continue;
                    if (!exposedAndSafe(w, p)) continue;
                    candidates.add(p.toImmutable());
                    if (candidates.size() > 6000) break;
                }
            }
        }
        Vec3d k = m.knocker().getPos();
        candidates.sort(Comparator.comparingDouble(b -> Vec3d.ofCenter(b).squaredDistanceTo(k)));
        int tested = 0;
        for (BlockPos cand : candidates) {
            if (tested++ > 24) break;
            BlockPos s = m.findStand(cand, 2, sp ->
                    Vec3d.ofBottomCenter(sp).add(0, 1.6, 0).squaredDistanceTo(Vec3d.ofCenter(cand)) <= 20.0);
            if (s == null) { bad.add(cand.asLong()); continue; }
            target = cand;
            stand = s;
            needed = 0;
            progress = 0;
            return true;
        }
        return false;
    }

    private static boolean exposedAndSafe(ServerWorld w, BlockPos p) {
        boolean exposed = false;
        for (Direction d : Direction.values()) {
            BlockState n = w.getBlockState(p.offset(d));
            if (n.getFluidState().isIn(FluidTags.LAVA)) return false;
            if (!n.isOpaque()) exposed = true;
        }
        return exposed;
    }

    /** Cheap check used by planners: is there anything of this resource Knocker could reach? */
    public static boolean exists(TaskManager m, Resource r) {
        GatherTask probe = new GatherTask(r, 1, false);
        return probe.pick(m, m.knocker().getBlockPos(), 24)
                || probe.pick(m, m.owner().getBlockPos(), 24);
    }
}
