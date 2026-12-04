package com.nablzz.bookcombiner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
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
    private static int limit, made, level, combining;
    private static boolean savedPauseOnFocus;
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
        fixes = 0;
        backoffUntil = 0;
        sessionStart = System.currentTimeMillis();
        var opts = Minecraft.getInstance().options; // keep running when the window isn't focused
        savedPauseOnFocus = opts.pauseOnLostFocus;
        opts.pauseOnLostFocus = false;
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
        mc.options.pauseOnLostFocus = savedPauseOnFocus;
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
        else if (m.contains("slow down")) slowDown();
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
        // Unattended: a pause menu that opened because the window lost focus would block every click.
        if (mc.gui.screen() instanceof PauseScreen && !mc.isWindowActive()) mc.gui.setScreen(null);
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
            if (s == null || (s.click && now < Math.max(nextClick, backoffUntil))) return;
            cur = queue.pollFirst();
            t0 = now;
            status = cur.name;
            if (cur.click) nextClick = now + cur.gap + Timing.extraGap();
            if (cur.act != null) cur.act.run();
            return;
        }
        boolean done = cur.done.getAsBoolean();
        if (cur == null) return; // the step stopped or restarted the macro
        if (done) {
            if (cur.measure) Timing.sample(now - t0);
            if (cur.after != null) cur.after.accept(cur.maxRetries - cur.retries[0]);
            cur = null;
        } else if (now - t0 > cur.timeout) {
            if (cur.retries[0]-- > 0) {
                queue.addFirst(cur);
                cur = null;
            } else {
                recover("the server didn't respond at: " + cur.name);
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

    // ---- the anvil: scan the GUI every frame, work out what's wrong / what's next, do ONE click ----------------

    private static long waitUntil, backoffUntil, actedAt, pairSince, previewAt, slowDownAt;
    private static String lastSnap = "";
    private static int stuck, previewTries, combineClicks, fixes;

    /** One step that drives the whole anvil. It doesn't follow a script: every frame it looks at the menu. */
    private static void combine() {
        waitUntil = actedAt = pairSince = previewAt = 0;
        lastSnap = "";
        stuck = previewTries = combineClicks = 0;
        first(List.of(new Step("Combining", null, Macro::anvilTick, Long.MAX_VALUE, new int[]{0}, 0, false, false, null, 0)));
    }

    /** What the anvil and inventory look like; any change means the server answered our last click. */
    private static String snapshot() {
        StringBuilder sb = new StringBuilder();
        for (ItemStack st : new ItemStack[]{item(LEFT), item(RIGHT), item(RESULT), carried()})
            sb.append(st.isEmpty() ? "-" : st.getItem() + "x" + st.getCount() + ":" + lvl(st)).append('|');
        for (var e : books(size(), size() + 36).entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        return sb.toString();
    }

    private static int lvl(ItemStack st) {
        return Books.level(st, Config.I.enchant);
    }

    private static String text(ItemStack st) {
        if (st.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(Books.plain(st.getHoverName().getString()));
        for (String l : Books.lore(st)) sb.append(' ').append(l);
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static long gap() {
        return Config.I.clickGapMs + Timing.extraGap();
    }

    /** Returns true when the anvil is finished (or the macro stopped / is recovering). */
    private static boolean anvilTick() {
        long now = System.currentTimeMillis();
        if (!open() || !isAnvilMenu()) {
            recover("the anvil menu closed");
            return true;
        }
        String snap = snapshot();
        if (!snap.equals(lastSnap)) { // the server did something
            if (actedAt > 0) Timing.sample(now - actedAt);
            actedAt = 0;
            lastSnap = snap;
            stuck = 0;
            waitUntil = Math.min(waitUntil, now + gap());
        }
        if (now < Math.max(waitUntil, backoffUntil)) return false;

        ItemStack hand = carried(), l = item(LEFT), r = item(RIGHT), res = item(RESULT);
        int ll = lvl(l), rl = lvl(r), hl = lvl(hand);
        TreeMap<Integer, List<Integer>> mine = books(size(), size() + 36);

        // 1. Something on the cursor: put it where it belongs.
        if (!hand.isEmpty()) {
            boolean partner = hl > 0 && mine.containsKey(hl);
            if (hl > 0 && l.isEmpty() && r.isEmpty() && partner) return act(LEFT, ContainerInput.PICKUP, "Placing books", now);
            if (hl > 0 && r.isEmpty() && ll == hl) return act(RIGHT, ContainerInput.PICKUP, "Placing books", now);
            List<Integer> free = freeSlots();
            if (free.isEmpty()) {
                stop("No free inventory slot for the book on your cursor.", false);
                return true;
            }
            return act(free.get(0), ContainerInput.PICKUP, "Putting book away", now);
        }
        // 2. Wrong things in the anvil: take them out.
        if (!l.isEmpty() && ll == 0) return act(LEFT, ContainerInput.QUICK_MOVE, "Fixing: removing wrong item", now);
        if (!r.isEmpty() && rl == 0) return act(RIGHT, ContainerInput.QUICK_MOVE, "Fixing: removing wrong item", now);
        if (ll > 0 && rl > 0 && ll != rl) return act(RIGHT, ContainerInput.QUICK_MOVE, "Fixing: books of different levels", now);
        if (ll == 0 && rl > 0) return act(RIGHT, ContainerInput.QUICK_MOVE, "Fixing: book in the wrong slot", now);
        if (!(ll > 0 && rl > 0)) pairSince = previewAt = 0;

        // 3. Combined: the result is waiting and both inputs are gone. Take it.
        if (Books.isBook(res) && l.isEmpty() && r.isEmpty()) {
            if (combineClicks > 0) Timing.combineDone(combineClicks - 1);
            combineClicks = previewTries = 0;
            return act(RESULT, ContainerInput.PICKUP, "Taking result", now);
        }
        // 4. A pair is in place.
        if (ll > 0 && rl > 0) {
            if (pairSince == 0) pairSince = now;
            String button = text(item(COMBINE));
            if (button.contains("don't have enough") || button.contains("not enough")) {
                stop("Not enough XP levels to combine.", false);
                return true;
            }
            if (Books.isBook(res)) { // the preview is up: wait the learned delay, then ONE left click
                if (previewAt == 0) {
                    previewAt = now;
                    Timing.sample(now - pairSince);
                }
                if (now - previewAt < Timing.combineDelay()) return false;
                combineClicks++;
                act(COMBINE, ContainerInput.PICKUP, "Combining", now);
                waitUntil = now + Timing.anvilRetry(); // re-clicked only if nothing changed by then
                return false;
            }
            if (now - pairSince < Math.max(2500, Timing.serverTimeout())) {
                status = "Waiting for preview";
                return false;
            }
            // No preview. Read the anvil to find out why.
            String why = text(res);
            boolean refused = why.contains("max") || why.contains("cannot") || why.contains("can't")
                    || why.contains("too high") || why.contains("not compatible") || why.contains("invalid");
            boolean lag = now - slowDownAt < 15_000;
            if (refused || (++previewTries >= 4 && !lag) || previewTries >= 8) {
                learnCap(ll, refused ? why : "no result appeared after 4 tries");
                return true;
            }
            say("§eNo preview yet" + (lag ? " (server said slow down)" : "") + ", re-placing the books (try " + previewTries + ")...");
            pairSince = 0;
            backoffUntil = now + 400L * previewTries;
            return act(RIGHT, ContainerInput.QUICK_MOVE, "Fixing: re-placing books", now);
        }
        // 5. One book on the left: add its partner, or take it out if there is none.
        if (ll > 0) {
            List<Integer> p = mine.get(ll);
            if (p != null) return act(p.get(0), ContainerInput.PICKUP, "Placing books", now);
            return act(LEFT, ContainerInput.QUICK_MOVE, "Fixing: book without a partner", now);
        }
        // 6. Empty anvil: start the next pair, or go and deposit.
        for (var e : mine.entrySet()) {
            if (e.getValue().size() >= 2) {
                combining = e.getKey();
                return act(e.getValue().get(0), ContainerInput.PICKUP, "Placing books", now);
            }
        }
        fixes = 0;
        List<Step> out = new ArrayList<>();
        out.add(close());
        out.addAll(visit("output chest", Config.I.output, () -> !isAnvilMenu(), Macro::deposit));
        first(out);
        return true;
    }

    /** One click, then wait for the server to change something (or retry when it doesn't). */
    private static boolean act(int slot, ContainerInput kind, String name, long now) {
        if (++stuck > 8) {
            recover("the anvil stopped responding (" + name + ")");
            return true;
        }
        status = name;
        clickSlot(slot, kind);
        actedAt = now;
        waitUntil = now + Timing.serverTimeout();
        return false;
    }

    /** Hypixel said "Whoa! Slow down there!": back off and click a bit slower from now on. */
    public static void slowDown() {
        slowDownAt = System.currentTimeMillis();
        backoffUntil = slowDownAt + 1500;
        Timing.slowedDown();
    }

    /** Something went wrong: close everything, wait, and start the cycle again (books in the inventory are finished first). */
    private static void recover(String why) {
        if (++fixes > 6) {
            stop("Gave up after 6 automatic fixes. Last problem: " + why, false);
            return;
        }
        say("§eProblem: " + why + ". Fixing it automatically (" + fixes + "/6)...");
        queue.clear();
        cur = null;
        backoffUntil = System.currentTimeMillis() + 1000 + Timing.ping() * 2L;
        var mc = Minecraft.getInstance();
        if (mc.gui.screen() != null) mc.player.closeContainer();
        queue.add(s("Recovering", null, () -> System.currentTimeMillis() >= backoffUntil, 10_000, 0, false));
        queue.add(s("Restarting", Macro::cycle, () -> true));
    }

    /** The anvil really refused two books of this level: remember the limit for this enchant. */
    private static void learnCap(int lv, String why) {
        Config c = Config.I;
        c.anvilCap(c.enchant); // makes sure the map exists
        c.anvilCap.put(Books.norm(c.enchant), lv);
        Config.save();
        stop("The anvil won't combine two " + c.enchant + " " + Books.roman(lv) + " books (" + why + "). "
                + "Saved: the catalogue now stops " + c.enchant + " at " + Books.roman(lv)
                + ". If that was wrong, reset it in the catalogue.", false);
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
