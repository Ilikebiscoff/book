package com.nablzz.bookcombiner;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reading Hypixel enchanted books: "Efficiency IV" in the lore (or name) -> level 4. */
public final class Books {
    private Books() {}

    public static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    public static String roman(int n) {
        return n >= 0 && n < ROMAN.length ? ROMAN[n] : String.valueOf(n);
    }

    public static String plain(String s) {
        return s.replaceAll("§.", "").trim();
    }

    public static boolean isBook(ItemStack st) {
        return st != null && !st.isEmpty() && st.is(Items.ENCHANTED_BOOK);
    }

    public static List<String> lore(ItemStack st) {
        List<String> out = new ArrayList<>();
        ItemLore lore = st.get(DataComponents.LORE);
        if (lore != null) for (Component c : lore.lines()) out.add(plain(c.getString()));
        return out;
    }

    /** Level of {@code enchant} on this book, 0 if it's not that book. */
    public static int level(ItemStack st, String enchant) {
        if (!isBook(st) || enchant.isEmpty()) return 0;
        String want = norm(enchant);
        List<String> texts = lore(st);
        texts.add(plain(st.getHoverName().getString()));
        for (String t : texts) {
            // "Turbo-Wheat V", "Ultimate Wise I": name words, then the level
            String[] w = t.split("\\s+");
            StringBuilder name = new StringBuilder();
            for (int k = 0; k < w.length && k < 5; k++) {
                int lv = romanValue(w[k]);
                if (lv > 0 && k > 0 && norm(name.toString()).equals(want)) return lv;
                name.append(w[k]);
            }
        }
        return 0;
    }

    public static int romanValue(String s) {
        for (int i = 1; i < ROMAN.length; i++) if (ROMAN[i].equals(s)) return i;
        return 0;
    }

    /** "Turbo-Wheat" / "turbo wheat" / "TURBO_WHEAT" -> "turbowheat". */
    public static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** How many levels a run of {@code n} books gains (16 -> 4). */
    public static int steps(int n) {
        int k = 0;
        while (n > 1) {
            n /= 2;
            k++;
        }
        return k;
    }

    /** 12345 -> "12.3k", 1234567 -> "1.23M". */
    public static String coins(double x) {
        double a = Math.abs(x);
        if (a >= 1_000_000) return String.format(Locale.ROOT, "%.2fM", x / 1_000_000);
        if (a >= 1_000) return String.format(Locale.ROOT, "%.1fk", x / 1_000);
        return String.format(Locale.ROOT, "%.0f", x);
    }
}
