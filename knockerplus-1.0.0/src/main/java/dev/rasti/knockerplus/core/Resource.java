package dev.rasti.knockerplus.core;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;

import java.util.function.Predicate;

/** What the player can ask Knocker to gather. Order matters for word matching (ores first). */
public enum Resource {
    COAL("уголь", new String[]{"угол", "угл"},
            s -> s.isOf(Blocks.COAL_ORE) || s.isOf(Blocks.DEEPSLATE_COAL_ORE),
            i -> i.isOf(Items.COAL)),
    IRON("железо", new String[]{"желез"},
            s -> s.isOf(Blocks.IRON_ORE) || s.isOf(Blocks.DEEPSLATE_IRON_ORE),
            i -> i.isOf(Items.RAW_IRON)),
    COPPER("медь", new String[]{"медь", "меди", "медн"},
            s -> s.isOf(Blocks.COPPER_ORE) || s.isOf(Blocks.DEEPSLATE_COPPER_ORE),
            i -> i.isOf(Items.RAW_COPPER)),
    GOLD("золото", new String[]{"золот"},
            s -> s.isOf(Blocks.GOLD_ORE) || s.isOf(Blocks.DEEPSLATE_GOLD_ORE),
            i -> i.isOf(Items.RAW_GOLD)),
    DIAMOND("алмазы", new String[]{"алмаз"},
            s -> s.isOf(Blocks.DIAMOND_ORE) || s.isOf(Blocks.DEEPSLATE_DIAMOND_ORE),
            i -> i.isOf(Items.DIAMOND)),
    REDSTONE("редстоун", new String[]{"редстоун", "редстон"},
            s -> s.isOf(Blocks.REDSTONE_ORE) || s.isOf(Blocks.DEEPSLATE_REDSTONE_ORE),
            i -> i.isOf(Items.REDSTONE)),
    LAPIS("лазурит", new String[]{"лазурит"},
            s -> s.isOf(Blocks.LAPIS_ORE) || s.isOf(Blocks.DEEPSLATE_LAPIS_ORE),
            i -> i.isOf(Items.LAPIS_LAZULI)),
    STONE("камень", new String[]{"булыжн", "камн", "камен", "камешк"},
            s -> s.isOf(Blocks.STONE) || s.isOf(Blocks.DEEPSLATE) || s.isOf(Blocks.COBBLESTONE),
            i -> i.isOf(Items.COBBLESTONE) || i.isOf(Items.COBBLED_DEEPSLATE)),
    LOG("дерево", new String[]{"дерев", "брев", "древес"},
            s -> s.isIn(BlockTags.LOGS),
            i -> i.isIn(ItemTags.LOGS)),
    SAND("песок", new String[]{"песок", "песк"},
            s -> s.isOf(Blocks.SAND) || s.isOf(Blocks.RED_SAND),
            i -> i.isOf(Items.SAND) || i.isOf(Items.RED_SAND)),
    GRAVEL("гравий", new String[]{"гравий", "гравия"},
            s -> s.isOf(Blocks.GRAVEL),
            i -> i.isOf(Items.GRAVEL)),
    DIRT("земля", new String[]{"земл", "грунт"},
            s -> s.isOf(Blocks.DIRT) || s.isOf(Blocks.GRASS_BLOCK),
            i -> i.isOf(Items.DIRT)),
    SEEDS("семена", new String[]{"семен", "семя", "семечк"},
            s -> s.isOf(Blocks.SHORT_GRASS) || s.isOf(Blocks.TALL_GRASS),
            i -> i.isOf(Items.WHEAT_SEEDS));

    public final String title;
    public final String[] stems;
    public final Predicate<BlockState> block;
    public final Predicate<ItemStack> item;

    Resource(String title, String[] stems, Predicate<BlockState> block, Predicate<ItemStack> item) {
        this.title = title;
        this.stems = stems;
        this.block = block;
        this.item = item;
    }

    public static Resource byName(String name) {
        for (Resource r : values()) if (r.name().equals(name)) return r;
        return null;
    }

    /** First resource whose stem occurs in the text, or null. */
    public static Resource find(String text) {
        for (Resource r : values()) for (String st : r.stems) if (text.contains(st)) return r;
        return null;
    }
}
