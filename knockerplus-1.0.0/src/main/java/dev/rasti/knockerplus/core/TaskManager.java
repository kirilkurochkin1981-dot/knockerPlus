package dev.rasti.knockerplus.core;

import com.theneru.knocker.entity.KnockerEntity;
import com.theneru.knocker.entity.KnockerHelp;
import dev.rasti.knockerplus.KnockerPlus;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Per-Knocker task engine. AI Knocker stays the owner of the entity, chat, jobs and carried items;
 * this class only queues stages, drives them tick by tick, and persists them to NBT.
 */
public final class TaskManager {
    private final KnockerEntity knocker;
    private final KnockerHelp help;
    private final List<ItemStack> carried;

    private final ArrayDeque<Task> queue = new ArrayDeque<>();
    private Task current;
    private UUID ownerId;
    private PlayerEntity owner;
    private ServerWorld world;
    private int planSize;
    private int ticks;
    private boolean internal;
    private boolean announceResume;
    private String lastSaid = "";
    private int lastSaidTick = -1000;

    // approach() state
    private Vec3d approachTarget;
    private double approachLastDist;
    private int approachTicks;
    private int stuck;

    public TaskManager(KnockerEntity knocker, KnockerHelp help, List<ItemStack> carried) {
        this.knocker = knocker;
        this.help = help;
        this.carried = carried;
    }

    // ------------------------------------------------------------------ accessors

    public KnockerEntity knocker() { return knocker; }
    public KnockerHelp help() { return help; }
    public List<ItemStack> carried() { return carried; }
    public ServerWorld world() { return world; }
    public PlayerEntity owner() { return owner; }
    public boolean isInternal() { return internal; }
    public boolean isIdle() { return current == null && queue.isEmpty(); }

    // ------------------------------------------------------------------ chat

    /** Returns the reply if the message was a plan command, otherwise null (AI Knocker handles it). */
    public String handleChat(PlayerEntity player, String message) {
        if (player == null || message == null || knocker.getWorld().isClient) return null;
        Parser.Result r = Parser.parse(message);
        switch (r.special()) {
            case CANCEL:
                if (isIdle()) return "Сейчас у меня нет поручений.";
                cancelAll();
                return "Понял. Останавливаю всё.";
            case STATUS:
                return isIdle() ? null : statusText();
            case RESUME:
                if (isIdle()) return "Мне нечего продолжать.";
                ownerId = player.getUuid();
                return "Продолжаю.";
            case HELP:
                return Parser.HELP_TEXT;
            default:
                break;
        }
        if (r.tasks().isEmpty()) return null;

        boolean replaced = !isIdle();
        cancelAll();
        ownerId = player.getUuid();
        owner = player;
        queue.addAll(r.tasks());
        planSize = r.tasks().size();
        return (replaced ? "Забываю прежнее. " : "") + r.reply();
    }

    public void cancelAll() {
        if (current != null) {
            try { current.cancel(this); } catch (RuntimeException ignored) {}
        }
        current = null;
        queue.clear();
        planSize = 0;
        try { help.cancelJob(); } catch (RuntimeException ignored) {}
        knocker.getNavigation().stop();
    }

    public String statusText() {
        StringBuilder sb = new StringBuilder();
        if (current != null) sb.append("Сейчас: ").append(current.progress(this)).append('.');
        else if (!queue.isEmpty()) sb.append("Сейчас: готовлюсь — ").append(queue.peekFirst().describe()).append('.');
        if (!queue.isEmpty() && current != null) {
            List<String> next = new ArrayList<>();
            for (Task t : queue) next.add(t.describe());
            sb.append(" Дальше: ").append(String.join("; ", next)).append('.');
        } else if (queue.size() > 1) {
            List<String> next = new ArrayList<>();
            boolean first = true;
            for (Task t : queue) { if (first) { first = false; continue; } next.add(t.describe()); }
            sb.append(" Дальше: ").append(String.join("; ", next)).append('.');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ tick

    /** Called every tick from KnockerHelp.tick. Returns true if Knocker's movement is driven by a task. */
    public boolean tick(PlayerEntity fromGame) {
        if (!(knocker.getWorld() instanceof ServerWorld sw)) return false;
        if (isIdle()) return false;
        if (!knocker.isAlive()) return false;
        world = sw;
        ticks++;

        owner = null;
        if (ownerId != null) {
            PlayerEntity o = sw.getPlayerByUuid(ownerId);
            if (o != null && o.isAlive()) owner = o;
        } else if (fromGame != null) {
            ownerId = fromGame.getUuid();
            owner = fromGame;
        }
        if (owner == null) return false; // paused: owner offline, dead or in another dimension

        if (announceResume) {
            announceResume = false;
            say("Продолжаю работу: " + statusText());
        }

        if (current == null) {
            current = queue.pollFirst();
            if (current == null) return false;
            try { current.start(this); } catch (RuntimeException e) { crash(e); return false; }
        }

        Task t = current;
        Task.Status st;
        try {
            st = t.tick(this);
        } catch (RuntimeException e) {
            crash(e);
            return false;
        }

        switch (st) {
            case DONE -> {
                current = null;
                if (queue.isEmpty()) {
                    if (planSize > 1) say("Все поручения выполнены.");
                    planSize = 0;
                }
            }
            case FAILED -> {
                String reason = t.failReason == null || t.failReason.isBlank() ? "что-то пошло не так" : t.failReason;
                cancelAll();
                say("Не получилось: " + reason + ". Остальной план отменён.");
            }
            case NEEDS -> {
                t.retries++;
                if (t.retries > 6 || t.prerequisites.isEmpty()) {
                    cancelAll();
                    say("Не получилось: не хватает ресурсов. Остальной план отменён.");
                } else {
                    ArrayDeque<Task> rebuilt = new ArrayDeque<>(t.prerequisites);
                    rebuilt.add(t);
                    rebuilt.addAll(queue);
                    queue.clear();
                    queue.addAll(rebuilt);
                    t.prerequisites = List.of();
                    current = null;
                }
            }
            default -> { }
        }
        return current != null && current.controlsMovement();
    }

    private void crash(RuntimeException e) {
        KnockerPlus.LOG.error("Knocker+ task crashed", e);
        cancelAll();
        say("Что-то сломалось, останавливаю план.");
    }

    // ------------------------------------------------------------------ helpers for tasks

    /** Runs a native AI Knocker chat command without Knocker+ intercepting it. */
    public String internalChat(String command) {
        internal = true;
        try {
            return help.handleChat(owner, command);
        } finally {
            internal = false;
        }
    }

    public void say(String text) {
        if (owner == null || text == null || text.isBlank()) return;
        if (text.equals(lastSaid) && ticks - lastSaidTick < 200) return;
        lastSaid = text;
        lastSaidTick = ticks;
        knocker.getChat().say(owner, text);
    }

    public boolean standable(BlockPos p) {
        ServerWorld w = world;
        var feet = w.getBlockState(p);
        var head = w.getBlockState(p.up());
        var floorPos = p.down();
        var floor = w.getBlockState(floorPos);
        return feet.getCollisionShape(w, p).isEmpty() && feet.getFluidState().isEmpty()
                && head.getCollisionShape(w, p.up()).isEmpty()
                && floor.isSideSolidFullSquare(w, floorPos, Direction.UP);
    }

    /** Nearest standable cell around a position (dy -2..+1) accepted by the filter, or null. */
    public BlockPos findStand(BlockPos around, int r, Predicate<BlockPos> ok) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        Vec3d from = knocker.getPos();
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    BlockPos p = around.add(dx, dy, dz);
                    if (!standable(p) || !ok.test(p)) continue;
                    double d = from.squaredDistanceTo(Vec3d.ofBottomCenter(p));
                    if (d < bd) { bd = d; best = p; }
                }
            }
        }
        return best;
    }

    public void teleport(Vec3d to) {
        knocker.getNavigation().stop();
        knocker.requestTeleport(to.x, to.y, to.z);
    }

    /**
     * Walks toward a point with vanilla navigation. If progress stalls (or the target is far away)
     * Knocker simply appears nearby, which suits the character. Returns true once within reach.
     */
    public boolean approach(Vec3d target, double reach) {
        double d2 = knocker.getPos().squaredDistanceTo(target);
        if (d2 <= reach * reach) {
            knocker.getNavigation().stop();
            stuck = 0;
            approachTarget = null;
            return true;
        }
        if (approachTarget == null || approachTarget.squaredDistanceTo(target) > 1.0) {
            approachTarget = target;
            approachTicks = 0;
            approachLastDist = Math.sqrt(d2);
            stuck = 0;
        }
        approachTicks++;
        var nav = knocker.getNavigation();
        if (approachTicks % 10 == 1 || !nav.isFollowingPath()) {
            nav.startMovingTo(target.x, target.y, target.z, 1.15);
        }
        if (approachTicks % 20 == 0) {
            double d = Math.sqrt(d2);
            stuck = d > approachLastDist - 0.4 ? stuck + 20 : 0;
            approachLastDist = d;
        }
        if (stuck >= 60 || d2 > 40.0 * 40.0) {
            BlockPos near = findStand(BlockPos.ofFloored(target), 2, p -> true);
            teleport(near != null ? Vec3d.ofBottomCenter(near) : target);
            stuck = 0;
            approachTicks = 0;
        }
        return false;
    }

    // ------------------------------------------------------------------ persistence

    public NbtCompound save() {
        NbtCompound n = new NbtCompound();
        if (ownerId != null) n.putString("owner", ownerId.toString());
        n.putInt("plan", planSize);
        NbtList list = new NbtList();
        List<Task> all = new ArrayList<>();
        if (current != null) all.add(current);
        all.addAll(queue);
        for (Task t : all) {
            NbtCompound c = new NbtCompound();
            c.putString("type", t.type());
            t.save(c);
            list.add(c);
        }
        n.put("tasks", list);
        return n;
    }

    public void load(NbtCompound n) {
        queue.clear();
        current = null;
        if (n.contains("owner")) {
            try { ownerId = UUID.fromString(n.getString("owner")); } catch (IllegalArgumentException ignored) {}
        }
        planSize = n.getInt("plan");
        NbtList list = n.getList("tasks", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            Task t = Task.load(list.getCompound(i));
            if (t != null) queue.add(t);
        }
        announceResume = !queue.isEmpty();
    }
}
