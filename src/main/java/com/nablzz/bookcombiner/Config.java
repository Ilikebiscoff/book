package com.nablzz.bookcombiner;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;

/** All settings + lifetime stats, stored as config/bookcombiner.json. */
public final class Config {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static Config I = new Config();

    // what to combine and where
    public String enchant = "";
    public int[] input, output, anvil;      // block positions, null = not set
    public boolean usePlacedAnvil = false;  // false = /anvil command, true = right-click a placed anvil
    public int booksPerRun = 16;            // 16 -> +4 levels (I->V, VI->X)
    public int startLevel = 0;              // level of the books to take; 0 = lowest level with enough books

    // speed (auto timing learns ping + the combine delay; combineDelayMs is added on top)
    public int turnMs = 160, clickGapMs = 45, combineDelayMs = 0, timeoutMs = 4000;
    public int shiftClickMs = 25;           // time per book moved with shift-click (0.025 s)
    public boolean autoTiming = true;
    public int learnedPingMs = 0, learnedDelayMs = 0, learnedGapMs = 0;

    // prices: false = instant buy/sell, true = buy order / sell offer
    public boolean useOrders = false;

    // catalogue filters / sort
    public int catMinStock = 64, catMinDaily = 5, catSort = 0;
    public boolean catHideLoss = true, catHideSuspicious = true;

    /** Learned from the game: enchant (normalized) -> highest level the anvil will make. */
    public java.util.Map<String, Integer> anvilCap = new java.util.HashMap<>();
    /** 2 = caps learned by the GUI-scanning anvil; older ones were often lag (Hypixel's "Slow down") and are dropped. */
    public int capVersion = 0;

    public int anvilCap(String enchant) {
        if (anvilCap == null) anvilCap = new java.util.HashMap<>();
        return anvilCap.getOrDefault(Books.norm(enchant), 10);
    }

    // safety / profit
    public boolean profitGuard = true;
    public double minProfit = 0, taxPct = 1.25;
    public int minXp = 0;

    // misc
    public boolean hud = true, autoUpdate = true, sound = true;

    // lifetime stats
    public long lifeBooks, lifeMs;
    public double lifeCoins;

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("bookcombiner.json");
    }

    public static void load() {
        try {
            if (Files.isRegularFile(file())) {
                Config c = GSON.fromJson(Files.readString(file()), Config.class);
                if (c != null) I = c;
                if (I.capVersion < 2) {
                    I.anvilCap = new java.util.HashMap<>();
                    I.capVersion = 2;
                    save();
                }
            }
        } catch (Exception e) {
            BookCombiner.LOG.warn("Couldn't read config, using defaults", e);
        }
    }

    public static void save() {
        try {
            Files.writeString(file(), GSON.toJson(I));
        } catch (Exception e) {
            BookCombiner.LOG.warn("Couldn't save config", e);
        }
    }

    public static BlockPos pos(int[] p) {
        return p == null ? null : new BlockPos(p[0], p[1], p[2]);
    }

    public static int[] arr(BlockPos p) {
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    public static String show(int[] p) {
        return p == null ? "not set" : p[0] + " " + p[1] + " " + p[2];
    }

    /** "ultimate wise" -> "Ultimate Wise". */
    public static String titleCase(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.trim().split("\\s+")) {
            if (w.isEmpty()) continue;
            if (!b.isEmpty()) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1).toLowerCase());
        }
        return b.toString();
    }
}
