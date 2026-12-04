package com.nablzz.bookcombiner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** /book: settings on the left, controls + live stats + profit on the right. */
public class BookScreen extends Screen {
    private static final int W = 384, H = 266, COL = 178, ROW = 22;
    private static final int[] BOOKS_PER_RUN = {2, 4, 8, 16, 32, 64};
    private static int runLimit;
    private int wx, wy;

    public BookScreen() {
        super(Component.literal("Book Combiner"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Config.save();
        super.onClose();
    }

    @Override
    protected void init() {
        Bazaar.refresh();
        Config c = Config.I;
        wx = (width - W) / 2;
        wy = (height - H) / 2;
        int lx = wx + 10, rx = wx + W - 10 - COL, half = (COL - 4) / 2;
        int y = wy + 26;

        // ---- left: setup
        EditBox book = new EditBox(font, lx, y, COL, 18, Component.literal("Book"));
        book.setMaxLength(40);
        book.setHint(Component.literal("Book, e.g. Ultimate Wise"));
        book.setValue(c.enchant);
        book.setResponder(v -> {
            String t = Config.titleCase(v);
            if (!t.equals(c.enchant)) c.startLevel = 0; // typed a different book: take its lowest level
            c.enchant = t;
        });
        addRenderableWidget(book);
        y += ROW;
        button(lx, y, COL, "Input chest: " + Config.show(c.input), () -> setPos(p -> c.input = p));
        y += ROW;
        button(lx, y, COL, "Output chest: " + Config.show(c.output), () -> setPos(p -> c.output = p));
        y += ROW;
        button(lx, y, half, c.usePlacedAnvil ? "Anvil: placed" : "Anvil: /anvil", () -> c.usePlacedAnvil = !c.usePlacedAnvil);
        button(lx + half + 4, y, half, "Set anvil" + (c.anvil == null ? "" : " ✔"), () -> setPos(p -> {
            c.anvil = p;
            c.usePlacedAnvil = true;
        }));
        y += ROW;
        button(lx, y, half, c.booksPerRun + "× " + (c.startLevel > 0 ? Books.roman(c.startLevel) + "→"
                + Books.roman(Math.min(10, c.startLevel + Books.steps(c.booksPerRun))) : "lowest"), () -> {
            c.booksPerRun = next(BOOKS_PER_RUN, c.booksPerRun);
            c.startLevel = 0;
        });
        EditBox minProfit = number(lx + half + 4, y, half, "Min profit", String.valueOf((long) c.minProfit),
                v -> c.minProfit = v);
        addRenderableWidget(minProfit);
        y += ROW;
        addRenderableWidget(new Slider(lx, y, COL, "Turn speed", 50, 500, " ms", () -> c.turnMs, v -> c.turnMs = v));
        y += ROW;
        addRenderableWidget(new Slider(lx, y, half, "Click", 0, 200, " ms", () -> c.clickGapMs, v -> c.clickGapMs = v));
        addRenderableWidget(new Slider(lx + half + 4, y, half, "Shift", 0, 200, " ms", () -> c.shiftClickMs, v -> c.shiftClickMs = v));
        y += ROW;
        addRenderableWidget(new Slider(lx, y, COL, "Combine delay", 0, 500, " ms", () -> c.combineDelayMs, v -> c.combineDelayMs = v));
        y += ROW;
        int third = (COL - 8) / 3;
        button(lx, y, third, "Guard " + onOff(c.profitGuard), () -> c.profitGuard = !c.profitGuard);
        button(lx + third + 4, y, third, "HUD " + onOff(c.hud), () -> c.hud = !c.hud);
        button(lx + 2 * (third + 4), y, third, "Sound " + onOff(c.sound), () -> c.sound = !c.sound);
        y += ROW;
        button(lx, y, half, "§6Catalogue", () -> Minecraft.getInstance().gui.setScreen(new CatalogScreen()));
        button(lx + half + 4, y, half, "Timing: " + (c.autoTiming ? "§aauto" : "§7manual"), () -> c.autoTiming = !c.autoTiming);

        // ---- right: controls
        y = wy + 26;
        button(rx, y, COL, Macro.running() ? "§cStop" : "§aStart", () -> {
            if (Macro.running()) Macro.stop("Stopped.", true);
            else {
                Config.save();
                Macro.start(runLimit);
                if (Macro.running()) onClose(); // close so the menus can open
            }
        });
        y += ROW;
        button(rx, y, half, Macro.paused() ? "Resume" : "Pause", Macro::togglePause);
        addRenderableWidget(number(rx + half + 4, y, half, "Runs (0 = ∞)", runLimit == 0 ? "" : "" + runLimit,
                v -> runLimit = (int) Math.max(0, v)));
        button(rx, wy + H - 30, half, "Check update", () -> Updater.run(false, false));
        button(rx + half + 4, wy + H - 30, half, "Auto-upd " + onOff(c.autoUpdate), () -> c.autoUpdate = !c.autoUpdate);
    }

    // ---- widgets -------------------------------------------------------------------------------------------

    private void button(int x, int y, int w, String label, Runnable onPress) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> {
            onPress.run();
            Config.save();
            rebuildWidgets();
        }).bounds(x, y, w, 20).build());
    }

    private EditBox number(int x, int y, int w, String hint, String value, java.util.function.DoubleConsumer set) {
        EditBox e = new EditBox(font, x + 1, y + 1, w - 2, 18, Component.literal(hint));
        e.setHint(Component.literal(hint));
        e.setValue(value);
        e.setResponder(v -> {
            try {
                set.accept(v.isBlank() ? 0 : Double.parseDouble(v.replace(",", "").replace("k", "000")));
            } catch (NumberFormatException ignored) {
                // keep the old value until it's a number
            }
        });
        return e;
    }

    /** Sets a position to the block under your crosshair (the screen doesn't move the crosshair). */
    private void setPos(Consumer<int[]> set) {
        HitResult h = Minecraft.getInstance().hitResult;
        if (h instanceof BlockHitResult b && h.getType() == HitResult.Type.BLOCK) {
            set.accept(Config.arr(b.getBlockPos()));
        } else {
            Macro.say("§cLook at the block first (close this screen, aim, then /book).");
        }
    }

    private static int next(int[] options, int cur) {
        for (int i = 0; i < options.length; i++) if (options[i] == cur) return options[(i + 1) % options.length];
        return options[0];
    }

    private static String onOff(boolean b) {
        return b ? "§aON" : "§7OFF";
    }

    private static final class Slider extends AbstractSliderButton {
        private final String label, unit;
        private final int min, max;
        private final IntConsumer set;

        Slider(int x, int y, int w, String label, int min, int max, String unit, IntSupplier get, IntConsumer set) {
            super(x, y, w, 20, Component.empty(), (get.getAsInt() - min) / (double) (max - min));
            this.label = label;
            this.unit = unit;
            this.min = min;
            this.max = max;
            this.set = set;
            updateMessage();
        }

        private int v() {
            return min + (int) Math.round(value * (max - min));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + v() + unit));
        }

        @Override
        protected void applyValue() {
            set.accept(v());
        }
    }

    // ---- drawing -------------------------------------------------------------------------------------------

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Ui.alpha = 1f;
        g.fill(0, 0, width, height, 0x88000000);
        Ui.shadow(g, wx, wy, W, H, 6);
        Ui.rrb(g, wx, wy, W, H, 6, Ui.WINDOW, Ui.LINE);
        Ui.hgrad(g, wx + 6, wy + 1, W - 12, 2, Ui.accent, Ui.withAlpha(Ui.accent, 0));
        Ui.bold(g, "Book Combiner", wx + 10, wy + 9, Ui.TEXT);
        Ui.textR(g, Updater.shortVersion(), wx + W - 10, wy + 9, Ui.DIM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partialTick) {
        super.extractRenderState(g, mx, my, partialTick);
        int x = wx + W - 10 - COL, y = wy + 26 + 2 * ROW + 4;
        for (String[] line : info()) {
            int col = line.length > 1 ? Integer.parseUnsignedInt(line[1], 16) : Ui.MUTED;
            Ui.text(g, Ui.fit(line[0], COL), x, y, col);
            y += 11;
        }
    }

    private List<String[]> info() {
        Config c = Config.I;
        List<String[]> l = new ArrayList<>();
        String problem = Macro.problem();
        l.add(new String[]{Macro.running() ? (Macro.paused() ? "Paused" : "Running: " + Macro.status)
                : problem.isEmpty() ? "Ready. " + Macro.status : problem, Macro.running() ? "FF34D399" : problem.isEmpty() ? "FFE7E9EF" : "FFFBBF24"});
        if (Macro.running() || Macro.made() > 0) {
            l.add(new String[]{"Session: " + Macro.made() + " books, " + Books.coins(Macro.coins()) + " ("
                    + Books.coins(Macro.coins() / Macro.hours()) + "/h)", "FFE7E9EF"});
        }
        double h = Math.max(1, c.lifeMs) / 3_600_000.0;
        l.add(new String[]{"Lifetime: " + c.lifeBooks + " books, " + Books.coins(c.lifeCoins) + " coins"});
        l.add(new String[]{String.format(java.util.Locale.ROOT, "  %.1f books/h, %s/h", c.lifeBooks / h, Books.coins(c.lifeCoins / h))});
        l.add(new String[]{"Timing: " + Timing.describe(), "FF5B6272"});
        if (c.enchant.isEmpty()) {
            l.add(new String[]{"Pick a book to see Bazaar profit."});
        } else if (!Bazaar.ready()) {
            l.add(new String[]{Bazaar.error.isEmpty() ? "Loading Bazaar prices..." : Bazaar.error, "FFF87171"});
        } else {
            l.add(new String[]{"Profit / run (" + (c.useOrders ? "orders" : "instant") + ", -" + c.taxPct + "% tax):", "FFE7E9EF"});
            int shown = 0;
            for (int lvl = 1; lvl <= 10 && shown < 5; lvl++) {
                Bazaar.Craft cr = Bazaar.craft(lvl);
                if (cr == null) continue;
                shown++;
                l.add(new String[]{" " + Books.roman(cr.from()) + " → " + Books.roman(Math.min(10, cr.to())) + ": "
                        + Books.coins(cr.cost()) + " → " + Books.coins(cr.value()) + " = " + Books.coins(cr.profit()),
                        cr.profit() >= 0 ? "FF34D399" : "FFF87171"});
            }
            if (shown == 0) l.add(new String[]{" " + c.enchant + " isn't sold on the Bazaar.", "FFF87171"});
        }
        if (!Updater.lastMessage.isEmpty()) l.add(new String[]{Updater.lastMessage, "FF5B6272"});
        return l;
    }
}
