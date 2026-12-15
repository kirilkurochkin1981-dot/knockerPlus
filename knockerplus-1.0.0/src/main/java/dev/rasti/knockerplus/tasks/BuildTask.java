package dev.rasti.knockerplus.tasks;

import dev.rasti.knockerplus.core.Inv;
import dev.rasti.knockerplus.core.Resource;
import dev.rasti.knockerplus.core.Task;
import dev.rasti.knockerplus.core.TaskManager;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FarmlandBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Smart Builder: picks a flat site near the owner, lays a foundation where the ground has gaps,
 * counts the materials it needs, asks the planner for the missing ones, then builds layer by layer.
 * The same engine builds a crop farm (farmland, water, seeds). Placement is idempotent, so a task
 * restored from NBT simply re-derives what is still missing.
 */
public final class BuildTask extends Task {

    public enum StructureType {
        HUT("укрытие", 3, 3, 2),
        HOUSE("дом", 5, 5, 3),
        BIG("большой дом", 7, 7, 4),
        FARM("ферма", 9, 9, 0);

        final String title;
        final int w, d, h;

        StructureType(String title, int w, int d, int h) {
            this.title = title;
            this.w = w;
            this.d = d;
            this.h = h;
        }
    }

    private enum Kind { CLEAR, MATERIAL, FARMLAND, WATER, CROP, TORCH }

    private record Cell(BlockPos pos, Kind kind, int y, double angle) {}

    private record Site(BlockPos origin, Direction front, double score) {}

    private static final double REACH_SQ = 36.0;
    private static final int PLACE_DELAY = 3;
    private static final double MAX_SITE_SCORE = 70.0;
    private static final int MIN_SEEDS = 12;

    private final StructureType type;
    private final Resource hint;
    private BlockPos origin;
    private Direction front;

    // transient build state
    private ArrayDeque<Cell> todo;
    private boolean planned;
    private Item primary;
    private int placed;
    private int cooldown;
    private int approachTicks;
    private int rotations;
    private int totalMaterialCells;

    public BuildTask(StructureType type, Resource hint) {
        this.type = type;
        this.hint = hint;
    }

    public static BuildTask load(NbtCompound n) {
        StructureType t;
        try { t = StructureType.valueOf(n.getString("st")); } catch (IllegalArgumentException e) { return null; }
        BuildTask b = new BuildTask(t, n.contains("hint") ? Resource.byName(n.getString("hint")) : null);
        if (n.contains("ox")) {
            b.origin = new BlockPos(n.getInt("ox"), n.getInt("oy"), n.getInt("oz"));
            Direction d = Direction.byName(n.getString("front"));
            b.front = d != null && d.getAxis().isHorizontal() ? d : Direction.SOUTH;
        }
        b.placed = n.getInt("placed");
        return b;
    }

    @Override public String type() { return "build"; }
    @Override public boolean controlsMovement() { return true; }

    @Override
    public String describe() {
        String base = type == StructureType.FARM ? "сделать ферму" : "построить " + type.title;
        if (hint == Resource.LOG) base += " из дерева";
        else if (hint == Resource.STONE) base += " из камня";
        else if (hint == Resource.DIRT) base += " из земли";
        return base;
    }

    @Override
    public String progress(TaskManager m) {
        if (!planned || todo == null) return describe() + " (планирую)";
        return describe() + " (поставил " + placed + ", осталось ~" + todo.size() + ")";
    }

    @Override
    public void save(NbtCompound n) {
        n.putString("st", type.name());
        if (hint != null) n.putString("hint", hint.name());
        if (origin != null) {
            n.putInt("ox", origin.getX());
            n.putInt("oy", origin.getY());
            n.putInt("oz", origin.getZ());
            n.putString("front", front.getName());
        }
        n.putInt("placed", placed);
    }

    @Override
    public void start(TaskManager m) {
        planned = false;
        todo = null;
        cooldown = 0;
        approachTicks = 0;
        rotations = 0;
    }

    // ------------------------------------------------------------------ tick

    @Override
    public Status tick(TaskManager m) {
        ServerWorld w = m.world();
        if (!planned) {
            if (origin == null) {
                Site s = pickSite(m);
                if (s == null) {
                    failReason = "не нашёл подходящего ровного места рядом";
                    return Status.FAILED;
                }
                origin = s.origin();
                front = s.front();
            }
            List<Cell> cells = generate(w);
            cells.sort(Comparator.<Cell>comparingInt(c -> c.kind() == Kind.CLEAR ? 0 : c.kind() == Kind.TORCH ? 2 : 1)
                    .thenComparingInt(Cell::y)
                    .thenComparingDouble(Cell::angle));
            todo = new ArrayDeque<>();
            totalMaterialCells = 0;
            for (Cell c : cells) {
                // crops can only be judged once the farmland below exists, so they always enter the queue
                if (c.kind() == Kind.CROP || needs(w, c, m)) {
                    todo.add(c);
                    if (c.kind() == Kind.MATERIAL) totalMaterialCells++;
                }
            }
            planned = true;
            Status shortage = checkMaterials(m);
            if (shortage != null) return shortage;
            m.say(type == StructureType.FARM
                    ? "Место выбрано. Начинаю делать ферму."
                    : "Место выбрано. Нужно " + totalMaterialCells + " блоков, начинаю строить.");
        }

        if (cooldown > 0) { cooldown--; return Status.RUNNING; }

        Cell c;
        while (true) {
            c = todo.peekFirst();
            if (c == null) return finish(m);
            if (needs(w, c, m)) break;
            todo.pollFirst();
        }

        if (c.kind() == Kind.MATERIAL && pickMaterial(m) == null) {
            Status s = checkMaterials(m);
            if (s != null) return s;
            failReason = "закончились блоки";
            return Status.FAILED;
        }

        Vec3d center = Vec3d.ofCenter(c.pos());
        if (m.knocker().getEyePos().squaredDistanceTo(center) > REACH_SQ) {
            BlockPos st = standFor(m, c);
            m.approach(Vec3d.ofBottomCenter(st), 1.2);
            if (++approachTicks > 300) { // cannot get close enough: skip this cell
                todo.pollFirst();
                approachTicks = 0;
            }
            return Status.RUNNING;
        }
        approachTicks = 0;

        if (c.kind() == Kind.MATERIAL) {
            Box box = new Box(c.pos());
            List<Entity> inside = w.getOtherEntities(null, box, e -> e.isAlive() && !(e instanceof ItemEntity));
            if (!inside.isEmpty()) {
                if (inside.contains(m.knocker())) {
                    m.teleport(Vec3d.ofBottomCenter(standFor(m, c)));
                } else {
                    boolean owner = false;
                    for (Entity e : inside) if (e instanceof PlayerEntity) owner = true;
                    if (owner) m.say("Отойди на секунду, мне нужно поставить блок.");
                }
                todo.addLast(todo.pollFirst());
                if (++rotations > todo.size() * 4 + 60) { // everything left is blocked: skip the head
                    todo.pollFirst();
                    rotations = 0;
                }
                cooldown = 5;
                return Status.RUNNING;
            }
        }
        rotations = 0;

        perform(m, w, c);
        todo.pollFirst();
        cooldown = PLACE_DELAY;
        return Status.RUNNING;
    }

    private Status finish(TaskManager m) {
        if (type == StructureType.FARM) {
            m.say("Ферма готова. Посажено культур: " + placed + ".");
        } else {
            m.say("Готово: " + type.title + " построен. Поставил блоков: " + placed + ".");
        }
        return Status.DONE;
    }

    // ------------------------------------------------------------------ materials

    private static final java.util.Set<Block> EXTRA_MATERIALS = java.util.Set.of(
            Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE, Blocks.BRICKS, Blocks.DIRT, Blocks.SANDSTONE,
            Blocks.SMOOTH_STONE, Blocks.MUD_BRICKS);

    private static boolean isMaterial(ItemStack s) {
        if (s.isEmpty() || !(s.getItem() instanceof BlockItem bi)) return false;
        Block b = bi.getBlock();
        BlockState d = b.getDefaultState();
        return d.isIn(BlockTags.PLANKS) || d.isIn(BlockTags.LOGS) || d.isIn(BlockTags.STONE_BRICKS)
                || d.isIn(BlockTags.BASE_STONE_OVERWORLD) || d.isIn(BlockTags.TERRACOTTA)
                || EXTRA_MATERIALS.contains(b);
    }

    private boolean countsAsMaterial(ItemStack s) {
        return isMaterial(s) && (hint == null || hint.item.test(s));
    }

    private ItemStack pickMaterial(TaskManager m) {
        List<ItemStack> carried = m.carried();
        if (primary != null) {
            for (ItemStack s : carried) if (!s.isEmpty() && s.isOf(primary)) return s;
            primary = null;
        }
        ItemStack best = null;
        for (ItemStack s : carried) {
            if (countsAsMaterial(s) && (best == null || s.getCount() > best.getCount())) best = s;
        }
        if (best == null) { // fall back to any building material
            for (ItemStack s : carried) {
                if (isMaterial(s) && (best == null || s.getCount() > best.getCount())) best = s;
            }
        }
        if (best != null) primary = best.getItem();
        return best;
    }

    private ItemStack seedStack(TaskManager m) {
        for (ItemStack s : m.carried()) if (cropFor(s) != null) return s;
        return null;
    }

    private static Block cropFor(ItemStack s) {
        if (s.isEmpty()) return null;
        if (s.isOf(Items.WHEAT_SEEDS)) return Blocks.WHEAT;
        if (s.isOf(Items.CARROT)) return Blocks.CARROTS;
        if (s.isOf(Items.POTATO)) return Blocks.POTATOES;
        if (s.isOf(Items.BEETROOT_SEEDS)) return Blocks.BEETROOTS;
        return null;
    }

    /** Returns NEEDS/FAILED when materials are short, or null when everything needed is on hand. */
    private Status checkMaterials(TaskManager m) {
        if (type == StructureType.FARM) {
            int seeds = 0;
            for (ItemStack s : m.carried()) if (cropFor(s) != null) seeds += s.getCount();
            if (seeds >= MIN_SEEDS) return null;
            prerequisites = List.of(new GatherTask(Resource.SEEDS, MIN_SEEDS, true));
            m.say("Для фермы нужны семена, сначала соберу их с травы.");
            return Status.NEEDS;
        }

        int need = 0;
        for (Cell c : todo) if (c.kind() == Kind.MATERIAL) need++;
        int have = Inv.count(m.carried(), this::countsAsMaterial);
        if (have >= need) return null;

        int missing = need - have + 4;
        Resource pickRes = null;
        if (hint != null) {
            pickRes = hint;
        } else {
            for (Resource r : new Resource[]{Resource.STONE, Resource.LOG, Resource.DIRT}) {
                if (GatherTask.exists(m, r)) { pickRes = r; break; }
            }
        }
        if (pickRes == null) {
            failReason = "рядом нет камня, дерева или земли для стройки";
            return Status.FAILED;
        }
        prerequisites = List.of(new GatherTask(pickRes, missing, false));
        m.say("Нужно " + need + " блоков, у меня " + have + ". Сначала добуду недостающее: " + pickRes.title + ".");
        return Status.NEEDS;
    }

    // ------------------------------------------------------------------ cells

    private BlockPos at(int lx, int y, int lz) {
        Direction right = front.rotateYClockwise();
        return origin.add(right.getOffsetX() * lx + front.getOffsetX() * lz, y,
                right.getOffsetZ() * lx + front.getOffsetZ() * lz);
    }

    private static boolean soft(BlockState s) {
        return !s.isAir() && s.isReplaceable() && s.getFluidState().isEmpty();
    }

    private List<Cell> generate(ServerWorld w) {
        List<Cell> out = new ArrayList<>();
        int hx = type.w / 2, hz = type.d / 2;

        if (type == StructureType.FARM) {
            for (int lx = -hx; lx <= hx; lx++) {
                for (int lz = -hz; lz <= hz; lz++) {
                    double ang = Math.atan2(lz, lx);
                    if (lx == 0 && lz == 0) {
                        out.add(new Cell(at(lx, -1, lz), Kind.WATER, -1, ang));
                    } else {
                        out.add(new Cell(at(lx, -1, lz), Kind.FARMLAND, -1, ang));
                        out.add(new Cell(at(lx, 0, lz), Kind.CROP, 0, ang));
                    }
                }
            }
            return out;
        }

        int h = type.h;
        for (int lx = -hx; lx <= hx; lx++) {
            for (int lz = -hz; lz <= hz; lz++) {
                double ang = Math.atan2(lz, lx);
                boolean perimeter = Math.abs(lx) == hx || Math.abs(lz) == hz;

                // clear plants and snow inside the volume
                for (int y = 0; y <= h; y++) {
                    BlockPos p = at(lx, y, lz);
                    if (soft(w.getBlockState(p))) out.add(new Cell(p, Kind.CLEAR, y, ang));
                }

                // foundation: fill gaps under the footprint (max 3 deep)
                int depth = 0;
                boolean grounded = false;
                for (int d = 1; d <= 3; d++) {
                    BlockState s = w.getBlockState(at(lx, -d, lz));
                    if ((!s.isAir() && !s.isReplaceable()) || !s.getFluidState().isEmpty()) { grounded = true; break; }
                    depth = d;
                }
                if (!grounded) depth = 3;
                for (int d = 1; d <= depth; d++) out.add(new Cell(at(lx, -d, lz), Kind.MATERIAL, -d, ang));

                // walls
                if (perimeter) {
                    for (int y = 0; y < h; y++) {
                        boolean door = lz == hz && lx == 0 && y < 2;
                        boolean corner = Math.abs(lx) == hx && Math.abs(lz) == hz;
                        boolean window = type != StructureType.HUT && y == 1 && !corner
                                && ((Math.abs(lx) == hx && Math.abs(lz) % 2 == 0 && Math.abs(lz) != hz)
                                || (lz == -hz && Math.abs(lx) % 2 == 0 && Math.abs(lx) != hx));
                        if (door || window) continue;
                        out.add(new Cell(at(lx, y, lz), Kind.MATERIAL, y, ang));
                    }
                }
                // roof
                out.add(new Cell(at(lx, h, lz), Kind.MATERIAL, h, ang));
            }
        }
        if (hx >= 2) out.add(new Cell(at(-(hx - 1), 0, -(hz - 1)), Kind.TORCH, 0, 0));
        return out;
    }

    private boolean needs(ServerWorld w, Cell c, TaskManager m) {
        BlockState s = w.getBlockState(c.pos());
        switch (c.kind()) {
            case MATERIAL:
                return s.isAir() || (s.isReplaceable() && s.getFluidState().isEmpty());
            case CLEAR:
                return soft(s);
            case TORCH:
                return s.isAir() && hasItem(m, Items.TORCH)
                        && w.getBlockState(c.pos().down()).isSideSolidFullSquare(w, c.pos().down(), Direction.UP);
            case FARMLAND: {
                BlockState above = w.getBlockState(c.pos().up());
                return (s.isOf(Blocks.DIRT) || s.isOf(Blocks.GRASS_BLOCK)) && (above.isAir() || soft(above));
            }
            case WATER:
                return s.isOf(Blocks.DIRT) || s.isOf(Blocks.GRASS_BLOCK) || s.isOf(Blocks.FARMLAND);
            case CROP:
                return (s.isAir() || soft(s)) && w.getBlockState(c.pos().down()).isOf(Blocks.FARMLAND)
                        && seedStack(m) != null;
            default:
                return false;
        }
    }

    private static boolean hasItem(TaskManager m, Item item) {
        for (ItemStack s : m.carried()) if (!s.isEmpty() && s.isOf(item)) return true;
        return false;
    }

    private void perform(TaskManager m, ServerWorld w, Cell c) {
        BlockPos pos = c.pos();
        Vec3d ctr = Vec3d.ofCenter(pos);
        m.knocker().getLookControl().lookAt(ctr.x, ctr.y, ctr.z);
        m.knocker().swingHand(Hand.MAIN_HAND);

        switch (c.kind()) {
            case CLEAR -> w.breakBlock(pos, false, m.knocker());
            case MATERIAL -> {
                ItemStack st = pickMaterial(m);
                if (st == null) return;
                Block b = ((BlockItem) st.getItem()).getBlock();
                if (put(w, pos, b.getDefaultState())) {
                    Inv.consumeOne(m.carried(), st);
                    placed++;
                }
            }
            case TORCH -> {
                for (ItemStack s : m.carried()) {
                    if (!s.isEmpty() && s.isOf(Items.TORCH)) {
                        if (put(w, pos, Blocks.TORCH.getDefaultState())) Inv.consumeOne(m.carried(), s);
                        break;
                    }
                }
            }
            case FARMLAND -> {
                BlockPos above = pos.up();
                if (soft(w.getBlockState(above))) w.breakBlock(above, false, m.knocker());
                put(w, pos, Blocks.FARMLAND.getDefaultState().with(FarmlandBlock.MOISTURE, 7));
            }
            case WATER -> put(w, pos, Blocks.WATER.getDefaultState());
            case CROP -> {
                ItemStack seed = seedStack(m);
                if (seed == null) return;
                Block crop = cropFor(seed);
                if (soft(w.getBlockState(pos))) w.breakBlock(pos, false, m.knocker());
                if (put(w, pos, crop.getDefaultState())) {
                    Inv.consumeOne(m.carried(), seed);
                    placed++;
                }
            }
        }
    }

    private static boolean put(ServerWorld w, BlockPos pos, BlockState state) {
        boolean ok = w.setBlockState(pos, state, Block.NOTIFY_ALL);
        if (ok) {
            w.playSound(null, pos, state.getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 0.8f, 1.0f);
        }
        return ok;
    }

    /** A standable cell 2 blocks outside the target cell, away from the site centre. */
    private BlockPos standFor(TaskManager m, Cell c) {
        int dx = c.pos().getX() - origin.getX();
        int dz = c.pos().getZ() - origin.getZ();
        Direction out;
        if (dx == 0 && dz == 0) out = front;
        else if (Math.abs(dx) >= Math.abs(dz)) out = dx >= 0 ? Direction.EAST : Direction.WEST;
        else out = dz >= 0 ? Direction.SOUTH : Direction.NORTH;
        BlockPos around = c.pos().offset(out, 2).withY(origin.getY());
        BlockPos st = m.findStand(around, 2, p -> true);
        if (st == null) st = m.findStand(origin.offset(front, type.d / 2 + 3), 3, p -> true);
        return st != null ? st : origin;
    }

    // ------------------------------------------------------------------ site selection

    private Site pickSite(TaskManager m) {
        ServerWorld w = m.world();
        PlayerEntity owner = m.owner();
        BlockPos base = owner.getBlockPos();
        double yaw = Math.toRadians(owner.getYaw());
        int[] radii = type == StructureType.FARM ? new int[]{6, 8, 11, 14} : new int[]{5, 7, 9, 12};

        Site best = null;
        for (int ri = 0; ri < radii.length; ri++) {
            for (int a = 0; a < 8; a++) {
                double ang = yaw + a * Math.PI / 4.0;
                int cx = base.getX() + (int) Math.round(-Math.sin(ang) * radii[ri]);
                int cz = base.getZ() + (int) Math.round(Math.cos(ang) * radii[ri]);
                double score = evaluate(w, cx, cz, owner);
                if (score >= 1e8) continue;
                score += radii[ri] * 0.3 + Math.min(a, 8 - a) * 0.4;
                if (best == null || score < best.score()) {
                    int y0 = groundLevel(w, cx, cz);
                    Direction f = Direction.getFacing(owner.getX() - cx, 0, owner.getZ() - cz);
                    if (!f.getAxis().isHorizontal()) f = Direction.SOUTH;
                    best = new Site(new BlockPos(cx, y0, cz), f, score);
                }
            }
        }
        return best != null && best.score() <= MAX_SITE_SCORE ? best : null;
    }

    private int groundLevel(ServerWorld w, int cx, int cz) {
        int hx = type.w / 2, hz = type.d / 2;
        Map<Integer, Integer> freq = new HashMap<>();
        for (int x = cx - hx; x <= cx + hx; x++) {
            for (int z = cz - hz; z <= cz + hz; z++) {
                freq.merge(w.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z), 1, Integer::sum);
            }
        }
        int bestY = 0, bestN = -1;
        for (Map.Entry<Integer, Integer> e : freq.entrySet()) {
            if (e.getValue() > bestN || (e.getValue() == bestN && e.getKey() < bestY)) {
                bestN = e.getValue();
                bestY = e.getKey();
            }
        }
        return bestY;
    }

    /** Lower is better; 1e9 means unusable. */
    private double evaluate(ServerWorld w, int cx, int cz, PlayerEntity owner) {
        int hx = type.w / 2, hz = type.d / 2;
        if (Math.abs(owner.getX() - cx) <= hx + 1.5 && Math.abs(owner.getZ() - cz) <= hz + 1.5) return 1e9;
        for (int x = cx - hx; x <= cx + hx; x += hx > 0 ? hx : 1) {
            for (int z = cz - hz; z <= cz + hz; z += hz > 0 ? hz : 1) {
                if (!w.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) return 1e9;
            }
        }
        int y0 = groundLevel(w, cx, cz);
        double score = 0;
        for (int x = cx - hx; x <= cx + hx; x++) {
            for (int z = cz - hz; z <= cz + hz; z++) {
                int h = w.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
                int diff = Math.abs(h - y0);
                score += diff == 0 ? 0 : diff == 1 ? 1 : diff == 2 ? 3 : 8;
                BlockPos below = new BlockPos(x, y0 - 1, z);
                BlockState gs = w.getBlockState(below);
                if (!gs.getFluidState().isEmpty()) score += 8;
                if (type == StructureType.FARM && !(gs.isOf(Blocks.DIRT) || gs.isOf(Blocks.GRASS_BLOCK))) score += 3;
                for (int y = y0; y <= y0 + type.h; y++) {
                    BlockState s = w.getBlockState(new BlockPos(x, y, z));
                    if (!s.isAir() && !s.isReplaceable()) score += 1.5;
                }
            }
        }
        return score;
    }
}
