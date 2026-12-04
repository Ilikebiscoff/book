package com.nablzz.bookcombiner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * The combiner. A queue of steps; each step does one thing (a click, a turn, a command) and then waits until the
 * SERVER shows the result, checked every frame. So it runs as fast as your ping allows and never clicks ahead.
 * Cycle: input chest -> take 16 books of one level -> anvil (/anvil or a placed one) -> combine 16->8->4->2->1
 * -> output chest -> repeat.
 */
public final class Macro {
    private Macro() {}

    // Hypixel anvil menu (6-row chest GUI)
    private static final int LEFT = 29, RIGHT = 33, COMBINE = 22, RESULT = 13;

    /** measure: time this step as a server round trip. after: told how many retries the step needed. */
    private record Step(String name, Runnable act, BooleanSupplier done, long timeout, int[] retries, int maxRetries,
                        boolean click, boolean measure, IntConsumer after, long gap) {}

    private static final Deque<Step> queue = new ArrayDeque<>();
    private static Step cur;
    private static long t0, nextClick, sessionStart, cycleStart;
    private static boolean running, paused;
    private static int limit, made, level, before, combining;
    private static double coins;
    public static volatile String status = "Idle";
    private static volatile String chatError;

    // ---- public control ------------------------------------------------------------------------------

    public static boolean running() {
        return running;
    }

    public static boolean paused() {
        return paused;
    }

    public static int made() {
        return made;
    }

    public static double coins() {
        return coins;
    }

    public static double hours() {
        return Math.max(1, System.currentTimeMillis() - sessionStart) / 3_600_000.0;
    }

    /** Empty string if ready to start, otherwise what's missing. */
    public static String problem() {
        Config c = Config.I;
        if (c.enchant.isEmpty()) return "Pick a book first.";
        if (c.input == null || c.output == null) return "Set the input and output chests.";
        if (c.usePlacedAnvil && c.anvil == null) return "Set the anvil (or switch to /anvil mode).";
        return "";
    }

    public static void start(int runLimit) {
        if (running) return;
        String p = problem();
        if (!p.isEmpty()) {
            say("§c" + p);
            return;
        }
        running = true;
        paused = false;
        limit = runLimit;
        made = 0;
        coins = 0;
        chatError = null;
        sessionStart = System.currentTimeMillis();
        Bazaar.refresh();
        say("§aStarted: §e" + Config.I.enchant + "§a books" + (limit > 0 ? " (" + limit + " runs)" : "")
                + ". §7END = stop, HOME = pause.");
        cycle();
    }

    public static void stop(String why, boolean ok) {
        if (!running) return;
        running = false;
        queue.clear();
        cur = null;
        Aim.cancel();
        var mc = Minecraft.getInstance();
        if (mc.player != null && open()) mc.player.closeContainer();
        Config c = Config.I;
        c.lifeBooks += made;
        c.lifeCoins += coins;
        c.lifeMs += System.currentTimeMillis() - sessionStart;
        Config.save();
        status = why;
        say((ok ? "§a" : "§c") + why);
        say(String.format(Locale.ROOT, "§7Session: %d books, %s coins, %s/h", made, Books.coins(coins), Books.coins(coins / hours())));
        if (c.sound && mc.player != null) mc.player.playSound(SoundEvents.PLAYER_LEVELUP, 1f, 1f);
    }

    public static void togglePause() {
        if (!running) return;
        paused = !paused;
        say(paused ? "§ePaused." : "§aResumed.");
    }

    /** Hypixel chat lines that mean we can't go on. */
    public static void onChat(String msg) {
        if (!running) return;
        String m = Books.plain(msg).toLowerCase(Locale.ROOT);
        if (m.contains("cookie buff")) chatError = "You need an active Booster Cookie for /anvil (or use a placed anvil).";
        else if (m.contains("enough") && (m.contains("experience") || m.contains("levels"))) chatError = "Not enough XP levels to combine.";
        else if (m.contains("inventory is full")) chatError = "Inventory is full.";
    }

    // ---- frame loop ----------------------------------------------------------------------------------------

    /** Called every frame (HUD) and every tick, always on the client thread. */
    public static void frame() {
        Aim.update();
        if (!running) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.gameMode == null) {
            stop("Disconnected.", false);
            return;
        }
        if (chatError != null) {
            stop(chatError, false);
            return;
        }
        if (paused) return;
        try {
            step();
        } catch (Exception e) {
            BookCombiner.LOG.error("Macro error", e);
            stop("Error: " + e, false);
        }
    }

    private static void step() {
        long now = System.currentTimeMillis();
        if (cur == null) {
            Step s = queue.peekFirst();
            if (s == null || (s.click && now < nextClick)) return;
            cur = queue.pollFirst();
            t0 = now;
            status = cur.name;
            if (cur.click) nextClick = now + cur.gap;
            if (cur.act != null) cur.act.run();
            return;
        }
        if (cur.done.getAsBoolean()) {
            if (cur.measure) Timing.sample(now - t0);
            if (cur.after != null) cur.after.accept(cur.maxRetries - cur.retries[0]);
            cur = null;
        } else if (now - t0 > cur.timeout) {
            if (cur.retries[0]-- > 0) {
                queue.addFirst(cur);
                cur = null;
            } else {
                if (cur.name.equals(PREVIEW)) learnCap();
                else stop("Server didn't respond at: " + cur.name, false);
            }
        }
    }

    // ---- step builders --------------------------------------------------------------------------------

    private static Step s(String name, Runnable act, BooleanSupplier done) {
        return s(name, act, done, Timing.serverTimeout(), 0, false);
    }

    private static Step s(String name, Runnable act, BooleanSupplier done, long timeout, int retries, boolean click) {
        return new Step(name, act, done, timeout, new int[]{retries}, retries, click, false, null, Config.I.clickGapMs);
    }

    /** A step the server has to answer: timed for the ping average. */
    private static Step server(String name, Runnable act, BooleanSupplier done, long timeout, int retries, boolean click,
                               IntConsumer after) {
        return new Step(name, act, done, timeout, new int[]{retries}, retries, click, true, after, Config.I.clickGapMs);
    }

    /** Shift-clicks (moving books) use the shift-click gap, 25 ms by default; every other click the click gap. */
    private static Step click(String name, int slot, ContainerInput kind, BooleanSupplier done) {
        long gap = kind == ContainerInput.QUICK_MOVE ? Config.I.shiftClickMs : Config.I.clickGapMs;
        return new Step(name, () -> clickSlot(slot, kind), done, Timing.serverTimeout(), new int[]{0}, 0, true, false, null, gap);
    }

    private static void first(List<Step> steps) {
        for (int i = steps.size() - 1; i >= 0; i--) queue.addFirst(steps.get(i));
    }

    private static Step close() {
        return s("Closing menu", () -> {
            if (Minecraft.getInstance().gui.screen() != null) Minecraft.getInstance().player.closeContainer();
        }, () -> Minecraft.getInstance().gui.screen() == null, 1500, 0, false);
    }

    /** Smooth turn to a block, right-click it, wait for its menu; then run {@code then}. */
    private static List<Step> visit(String what, int[] where, BooleanSupplier menuOk, Runnable then) {
        BlockPos pos = Config.pos(where);
        List<Step> l = new ArrayList<>();
        l.add(s("Turning to " + what, () -> Aim.turnTo(pos, Config.I.turnMs), () -> Aim.lookingAt(pos) != null, 1500, 1, false));
        l.add(server("Opening " + what, () -> use(pos), () -> open() && menu().getStateId() != 0 && menuOk.getAsBoolean(),
                Timing.serverTimeout(), 2, true, null));
        l.add(s(what, then, () -> true));
        return l;
    }

    private static void use(BlockPos pos) {
        var mc = Minecraft.getInstance();
        BlockHitResult hit = Aim.lookingAt(pos);
        if (hit == null) return; // retried by the step timeout
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
    }

    // ---- the cycle ---------------------------------------------------------------------------------------

    private static void cycle() {
        queue.clear();
        cur = null;
        level = 0;
        cycleStart = System.currentTimeMillis();
        var mc = Minecraft.getInstance();
        Config c = Config.I;
        if (c.minXp > 0 && mc.player.experienceLevel < c.minXp) {
            stop("XP level is below " + c.minXp + ".", false);
            return;
        }
        Bazaar.refresh();
        var inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            if (Books.level(inv.getItem(i), c.enchant) > 0) {
                say("§eFinishing the books already in your inventory first.");
                queueAnvil();
                return;
            }
        }
        first(visit("input chest", c.input, () -> !isAnvilMenu(), Macro::take));
    }

    private static void take() {
        Config c = Config.I;
        int need = c.booksPerRun;
        TreeMap<Integer, List<Integer>> byLevel = books(0, size());
        int lvl = 0;
        for (var e : byLevel.entrySet()) {
            if (e.getValue().size() >= need && (c.startLevel <= 0 || e.getKey() == c.startLevel)) {
                lvl = e.getKey();
                break;
            }
        }
        if (lvl == 0) {
            String which = c.startLevel > 0 ? " " + Books.roman(c.startLevel) : " of one level";
            stop("No " + need + " " + c.enchant + which + " books left in the input chest. All done!", true);
            return;
        }
        if (freeSlots().size() < need) {
            stop("Need " + need + " free inventory slots.", false);
            return;
        }
        Bazaar.Craft cr = Bazaar.craft(lvl);
        if (c.profitGuard && cr != null && cr.profit() < c.minProfit) {
            stop(c.enchant + " " + Books.roman(lvl) + " would make " + Books.coins(cr.profit())
                    + " (minimum " + Books.coins(c.minProfit) + "). Stopped to avoid a loss.", false);
            return;
        }
        level = lvl;
        List<Step> l = new ArrayList<>();
        for (int slot : byLevel.get(lvl).subList(0, need)) {
            l.add(click("Taking books", slot, ContainerInput.QUICK_MOVE, () -> item(slot).isEmpty()));
        }
        l.add(s("Waiting for books", null, () -> count() >= need && carried().isEmpty()));
        l.add(close());
        first(l);
        queueAnvil();
    }

    private static void queueAnvil() {
        Config c = Config.I;
        if (c.usePlacedAnvil) {
            queue.addAll(visit("anvil", c.anvil, Macro::anvilReady, Macro::combine));
        } else {
            queue.add(server("/anvil", () -> Minecraft.getInstance().player.connection.sendCommand("anvil"),
                    Macro::anvilReady, Timing.serverTimeout(), 1, true, null));
            queue.add(s("Combining", Macro::combine, () -> true));
        }
    }

    private static boolean anvilReady() {
        return open() && isAnvilMenu() && size() >= 54 && !item(COMBINE).isEmpty();
    }

    private static void combine() {
        TreeMap<Integer, List<Integer>> mine = books(size(), size() + 36);
        List<Integer> pair = null;
        for (var e : mine.entrySet()) {
            if (e.getValue().size() >= 2) {
                pair = e.getValue();
                break;
            }
        }
        if (pair == null) { // one book left: deposit it
            List<Step> l = new ArrayList<>();
            l.add(close());
            l.addAll(visit("output chest", Config.I.output, () -> !isAnvilMenu(), Macro::deposit));
            first(l);
            return;
        }
        before = count();
        combining = levelOf(mine, pair);
        int a = pair.get(0), b = pair.get(1);
        BooleanSupplier holding = () -> !carried().isEmpty();
        first(List.of(
                click("Placing books", a, ContainerInput.PICKUP, holding),
                click("Placing books", LEFT, ContainerInput.PICKUP, () -> carried().isEmpty() && Books.isBook(item(LEFT))),
                click("Placing books", b, ContainerInput.PICKUP, holding),
                click("Placing books", RIGHT, ContainerInput.PICKUP, () -> carried().isEmpty() && Books.isBook(item(RIGHT))),
                // PING WAIT: Hypixel only shows the preview once the server has accepted both books.
                // no preview at all = Hypixel won't combine these two books (or the server lagged badly)
                server(PREVIEW, null, () -> Books.isBook(item(RESULT)), Math.max(2500, Timing.serverTimeout()), 0, false, null),
                s("Waiting for server", null, () -> System.currentTimeMillis() - t0 >= Timing.combineDelay(), 60_000, 0, false),
                // re-clicks quickly if the server ignored it; each re-click teaches Timing a longer delay
                // ONE normal left click on the anvil. It's only clicked again if, after a ping-based wait, both
                // books are still sitting there (the server ignored the click) - never once the combine went through.
                server("Combining", Macro::clickAnvil, Macro::combined, Timing.anvilRetry(), 6, true, Timing::combineDone),
                click("Taking result", RESULT, ContainerInput.PICKUP, () -> Books.isBook(carried()) || stored()),
                s("Taking result", Macro::storeCarried, Macro::stored, Timing.serverTimeout(), 0, true),
                s("Combining", Macro::combine, () -> true)));
    }

    private static final String PREVIEW = "Waiting for preview";

    private static int levelOf(TreeMap<Integer, List<Integer>> m, List<Integer> pair) {
        for (var e : m.entrySet()) if (e.getValue() == pair) return e.getKey();
        return 0;
    }

    /** The anvil showed no result for two books of level {@code combining}: remember the limit for this enchant. */
    private static void learnCap() {
        Config c = Config.I;
        if (combining > 0) {
            c.anvilCap(c.enchant); // makes sure the map exists
            c.anvilCap.put(Books.norm(c.enchant), combining);
            Config.save();
        }
        stop("The anvil won't combine two " + c.enchant + " " + Books.roman(combining) + " books (no result appeared). "
                + "Saved: the catalogue now stops " + c.enchant + " at " + Books.roman(combining)
                + ". If that was just lag, reset it in the catalogue.", false);
    }

    private static void clickAnvil() {
        if (Books.isBook(item(LEFT)) && Books.isBook(item(RIGHT)) && carried().isEmpty()) {
            clickSlot(COMBINE, ContainerInput.PICKUP); // PICKUP + button 0 = a single left click
        }
    }

    private static boolean combined() {
        return carried().isEmpty() && !Books.isBook(item(LEFT)) && !Books.isBook(item(RIGHT)) && Books.isBook(item(RESULT));
    }

    private static boolean stored() {
        return carried().isEmpty() && !Books.isBook(item(RESULT)) && count() == before - 1;
    }

    private static void storeCarried() {
        if (carried().isEmpty()) return; // Hypixel already moved it
        List<Integer> free = freeSlots();
        if (free.isEmpty()) stop("No free slot for the combined book.", false);
        else clickSlot(free.get(0), ContainerInput.PICKUP);
    }

    private static void deposit() {
        List<Step> l = new ArrayList<>();
        for (var e : books(size(), size() + 36).values()) {
            for (int slot : e) l.add(click("Storing book", slot, ContainerInput.QUICK_MOVE, () -> item(slot).isEmpty()));
        }
        l.add(s("Storing book", null, () -> count() == 0, 3000, 0, false));
        l.add(close());
        l.add(s("Done", Macro::finish, () -> true));
        first(l);
    }

    private static void finish() {
        double secs = (System.currentTimeMillis() - cycleStart) / 1000.0;
        StringBuilder msg = new StringBuilder();
        if (level > 0) {
            made++;
            msg.append(String.format(Locale.ROOT, "§aMade %s %s in %.1fs", Config.I.enchant,
                    Books.roman(Math.min(10, level + Books.steps(Config.I.booksPerRun))), secs));
            Bazaar.Craft cr = Bazaar.craft(level);
            if (cr != null) {
                coins += cr.profit();
                msg.append(" §7| §6").append(Books.coins(cr.profit())).append(" §7| ")
                        .append(Books.coins(coins / hours())).append("/h");
            }
        } else {
            msg.append(String.format(Locale.ROOT, "§aStored leftovers in %.1fs", secs));
        }
        say(msg.toString());
        if (limit > 0 && made >= limit) stop("Made " + made + " books (run limit).", true);
        else cycle();
    }

    // ---- menu helpers ----------------------------------------------------------------------------------

    private static AbstractContainerMenu menu() {
        return Minecraft.getInstance().player.containerMenu;
    }

    private static boolean open() {
        var mc = Minecraft.getInstance();
        return mc.gui.screen() != null && menu() != mc.player.inventoryMenu && menu().slots.size() > 36;
    }

    private static boolean isAnvilMenu() {
        var s = Minecraft.getInstance().gui.screen();
        return s != null && Books.plain(s.getTitle().getString()).toLowerCase(Locale.ROOT).contains("anvil");
    }

    private static int size() {
        return menu().slots.size() - 36;
    }

    private static ItemStack item(int slot) {
        return menu().getSlot(slot).getItem();
    }

    private static ItemStack carried() {
        return menu().getCarried();
    }

    private static void clickSlot(int slot, ContainerInput kind) {
        var mc = Minecraft.getInstance();
        mc.gameMode.handleContainerInput(menu().containerId, slot, 0, kind, mc.player);
    }

    /** level -> slots of matching books in [from, to). */
    private static TreeMap<Integer, List<Integer>> books(int from, int to) {
        TreeMap<Integer, List<Integer>> m = new TreeMap<>();
        for (int i = from; i < to; i++) {
            int lv = Books.level(item(i), Config.I.enchant);
            if (lv > 0) m.computeIfAbsent(lv, k -> new ArrayList<>()).add(i);
        }
        return m;
    }

    /** Matching books in the player part of the open menu. */
    private static int count() {
        int n = 0;
        for (var l : books(size(), size() + 36).values()) n += l.size();
        return n;
    }

    private static List<Integer> freeSlots() {
        List<Integer> l = new ArrayList<>();
        for (int i = size(); i < size() + 36; i++) if (item(i).isEmpty()) l.add(i);
        return l;
    }

    public static void say(String s) {
        var p = Minecraft.getInstance().player;
        if (p != null) p.sendSystemMessage(Component.literal("§d[Books] §f" + s));
    }
}
