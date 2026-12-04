package com.nablzz.bookcombiner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;

/**
 * Every enchanted book on the Bazaar that can be combined, with profit per run, ROI, stock, daily volume and
 * estimated profit per day. Sort + filters along the top; click a row to select that book.
 */
public class CatalogScreen extends Screen {
    private static final int W = 470, H = 270, ROW = 12, TOP = 52;
    private static final int[] MIN_STOCK = {0, 16, 64, 256, 1024, 4096};
    private static final int[] MIN_DAILY = {0, 1, 5, 20, 100, 500};
    // column x offsets inside the window, and headers
    private static final int[] COLX = {8, 150, 205, 245, 300, 345, 390, 430};
    private static final String[] HEAD = {"Book", "Profit", "ROI", "Cost", "Stock", "Buys/d", "Sells/d", "Profit/d"};

    private int wx, wy;
    private double scroll;
    private List<Bazaar.Craft> rows = List.of();
    private long builtAt;

    public CatalogScreen() {
        super(Component.literal("Book catalogue"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Config.save();
        Minecraft.getInstance().gui.setScreen(new BookScreen());
    }

    @Override
    protected void init() {
        Bazaar.refresh();
        Config c = Config.I;
        wx = (width - W) / 2;
        wy = (height - H) / 2;
        int x = wx + 8, y = wy + 24, gap = 4;
        x += button(x, y, 86, "Sort: " + Bazaar.SORTS[Math.floorMod(c.catSort, Bazaar.SORTS.length)],
                () -> c.catSort = (c.catSort + 1) % Bazaar.SORTS.length) + gap;
        x += button(x, y, 72, "Stock ≥ " + c.catMinStock, () -> c.catMinStock = next(MIN_STOCK, c.catMinStock)) + gap;
        x += button(x, y, 80, "Sells/d ≥ " + c.catMinDaily, () -> c.catMinDaily = next(MIN_DAILY, c.catMinDaily)) + gap;
        x += button(x, y, 70, "Losses " + (c.catHideLoss ? "§7hidden" : "§cshown"), () -> c.catHideLoss = !c.catHideLoss) + gap;
        addRenderableWidget(Button.builder(Component.literal("Drop-only " + (c.catHideSuspicious ? "§7hidden" : "§eshown")), b -> {
            c.catHideSuspicious = !c.catHideSuspicious;
            Config.save();
            rebuildWidgets();
        }).bounds(wx + 8, wy + H - 26, 96, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Reset learned limits (" + c.anvilCap.size() + ")"), b -> {
            c.anvilCap.clear();
            Config.save();
            rebuildWidgets();
        }).bounds(wx + 108, wy + H - 26, 150, 20).build());
        x += button(x, y, 78, c.useOrders ? "Prices: orders" : "Prices: instant", () -> c.useOrders = !c.useOrders) + gap;
        button(x, y, wx + W - 8 - x, "Back", this::onClose);
        builtAt = 0;
    }

    private int button(int x, int y, int w, String label, Runnable r) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> {
            r.run();
            Config.save();
            rebuildWidgets();
        }).bounds(x, y, w, 20).build());
        return w;
    }

    private static int next(int[] opts, int cur) {
        for (int i = 0; i < opts.length; i++) if (opts[i] == cur) return opts[(i + 1) % opts.length];
        return opts[0];
    }

    private int visibleRows() {
        return (H - TOP - 44) / ROW;
    }

    // ---- input ---------------------------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
        if (super.mouseClicked(e, doubleClick)) return true;
        int i = (int) ((e.y() - (wy + TOP + ROW)) / ROW) + (int) scroll;
        if (e.x() >= wx && e.x() < wx + W && e.y() >= wy + TOP + ROW && i >= 0 && i < rows.size()
                && i < (int) scroll + visibleRows()) {
            Bazaar.Craft cr = rows.get(i);
            Config.I.enchant = cr.enchant();
            Config.I.startLevel = cr.from();
            Config.I.booksPerRun = cr.books();
            Config.save();
            Macro.say("Selected §e" + cr.enchant() + "§f: " + cr.books() + "× " + Books.roman(cr.from()) + " → "
                    + Books.roman(Math.min(10, cr.to())) + " (" + Books.coins(cr.profit()) + " per run)");
            onClose();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        scroll = Math.max(0, Math.min(Math.max(0, rows.size() - visibleRows()), scroll - sy * 3));
        return true;
    }

    // ---- drawing ---------------------------------------------------------------------------------------------

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Ui.alpha = 1f;
        g.fill(0, 0, width, height, 0x88000000);
        Ui.shadow(g, wx, wy, W, H, 6);
        Ui.rrb(g, wx, wy, W, H, 6, Ui.WINDOW, Ui.LINE);
        Ui.hgrad(g, wx + 6, wy + 1, W - 12, 2, Ui.accent, Ui.withAlpha(Ui.accent, 0));
        Ui.bold(g, "Book catalogue", wx + 8, wy + 9, Ui.TEXT);
        Config c = Config.I;
        Ui.textR(g, "best route to each book's highest level, " + (c.useOrders ? "order" : "instant") + " prices, -"
                + c.taxPct + "% tax", wx + W - 8, wy + 9, Ui.DIM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partialTick) {
        super.extractRenderState(g, mx, my, partialTick);
        if (System.currentTimeMillis() - builtAt > 1000) { // prices refresh in the background
            rows = Bazaar.catalogue();
            builtAt = System.currentTimeMillis();
            scroll = Math.min(scroll, Math.max(0, rows.size() - visibleRows()));
        }
        int y = wy + TOP;
        for (int i = 0; i < HEAD.length; i++) {
            boolean sorted = HEAD[i].equals(Bazaar.SORTS[Math.floorMod(Config.I.catSort, Bazaar.SORTS.length)])
                    || (i == 2 && Config.I.catSort == 2);
            Ui.text(g, HEAD[i], wx + COLX[i], y, sorted ? Ui.accent : Ui.MUTED);
        }
        Ui.fill(g, wx + 6, y + ROW - 2, W - 12, 1, Ui.LINE);
        y += ROW;

        if (!Bazaar.ready()) {
            Ui.text(g, Bazaar.error.isEmpty() ? "Loading Bazaar prices..." : Bazaar.error, wx + 8, y + 4, Ui.WARN);
            return;
        }
        if (rows.isEmpty()) {
            Ui.text(g, "No books match these filters. Lower \"Stock\" or \"Sells/d\", or show losses.", wx + 8, y + 4, Ui.MUTED);
            return;
        }
        int first = (int) scroll, last = Math.min(rows.size(), first + visibleRows());
        for (int i = first; i < last; i++) {
            Bazaar.Craft cr = rows.get(i);
            boolean hover = mx >= wx && mx < wx + W && my >= y && my < y + ROW;
            boolean selected = Books.norm(cr.enchant()).equals(Books.norm(Config.I.enchant));
            int n = cr.books();
            if (hover || selected) Ui.fill(g, wx + 4, y - 1, W - 8, ROW, hover ? Ui.CARD_HI : Ui.CARD);
            String route = " " + Books.roman(cr.from()) + "→" + Books.roman(Math.min(10, cr.to())) + " ×" + n;
            String name = Ui.fit(cr.enchant(), COLX[1] - COLX[0] - 4 - Ui.tw(route)) + route;
            int pc = cr.profit() >= 0 ? Ui.GOOD : Ui.BAD;
            Ui.text(g, Ui.fit(name, COLX[1] - COLX[0] - 4), wx + COLX[0], y, cr.suspicious() ? Ui.WARN : Ui.TEXT);
            Ui.text(g, Books.coins(cr.profit()), wx + COLX[1], y, pc);
            Ui.text(g, String.format(Locale.ROOT, "%.0f%%", cr.roi()), wx + COLX[2], y, pc);
            Ui.text(g, Books.coins(cr.cost()), wx + COLX[3], y, Ui.MUTED);
            Ui.text(g, Books.coins(cr.inStock()), wx + COLX[4], y, cr.inStock() >= n ? Ui.TEXT : Ui.WARN);
            Ui.text(g, Books.coins(cr.inPerDay()), wx + COLX[5], y, Ui.MUTED);
            Ui.text(g, Books.coins(cr.outPerDay()), wx + COLX[6], y, cr.outPerDay() >= 1 ? Ui.TEXT : Ui.WARN);
            Ui.text(g, Books.coins(cr.profitPerDay()), wx + COLX[7], y, Ui.GOOD);
            y += ROW;
        }
        Ui.text(g, Ui.fit(rows.size() + " of " + Bazaar.lastTotal + " books · scroll · click a row to select it · Profit/d = profit × runs/day"
                + " the market can absorb", W - 16), wx + 8, wy + H - 38, Ui.DIM);
    }
}
