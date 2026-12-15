package dev.rasti.knockerplus.core;

import net.minecraft.item.ItemStack;

import java.util.List;
import java.util.function.Predicate;

/** Helpers for AI Knocker's native "carried" list (it holds at most nine stacks). */
public final class Inv {
    public static final int MAX_STACKS = 9;

    private Inv() {}

    public static int count(List<ItemStack> list, Predicate<ItemStack> p) {
        int n = 0;
        for (ItemStack s : list) if (!s.isEmpty() && p.test(s)) n += s.getCount();
        return n;
    }

    /** Adds a stack; returns how many items did NOT fit. */
    public static int add(List<ItemStack> list, ItemStack in) {
        int left = in.getCount();
        for (ItemStack s : list) {
            if (left <= 0) break;
            if (!s.isEmpty() && s.getCount() < s.getMaxCount()
                    && ItemStack.areItemsAndComponentsEqual(s, in)) {
                int m = Math.min(left, s.getMaxCount() - s.getCount());
                s.increment(m);
                left -= m;
            }
        }
        while (left > 0 && list.size() < MAX_STACKS) {
            int m = Math.min(left, in.getMaxCount());
            list.add(in.copyWithCount(m));
            left -= m;
        }
        return left;
    }

    public static void consumeOne(List<ItemStack> list, ItemStack s) {
        s.decrement(1);
        if (s.isEmpty()) list.remove(s);
    }

    public static boolean isFull(List<ItemStack> list) {
        if (list.size() < MAX_STACKS) return false;
        for (ItemStack s : list) if (s.getCount() < s.getMaxCount()) return false;
        return true;
    }
}
