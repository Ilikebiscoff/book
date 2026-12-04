package com.nablzz.bookcombiner;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Book Combiner: /bookmacro opens the screen. Also /bookmacro catalogue | start [runs] | stop | pause | profit | update [check].
 * END stops, HOME pauses (they work inside menus too).
 */
public class BookCombiner implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("bookcombiner");
    private static boolean openScreen, openCatalog, showProfit, endWasDown, homeWasDown;

    @Override
    public void onInitializeClient() {
        Config.load();

        // Every frame: run the macro (fast reactions + smooth turns) and draw the HUD.
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("bookcombiner", "hud"), BookCombiner::hud);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick); // still runs when the HUD is hidden (F1)

        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            if (!overlay) Macro.onChat(msg.getString());
        });
        ClientPlayConnectionEvents.JOIN.register((h, s, mc) -> Updater.onJoin());
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> mc.execute(() -> Macro.stop("Disconnected.", false)));

        ClientCommandRegistrationCallback.EVENT.register((d, reg) -> d.register(ClientCommands.literal("bookmacro")
                .executes(c -> {
                    openScreen = true;
                    return 1;
                })
                .then(ClientCommands.literal("start")
                        .executes(c -> run(() -> Macro.start(0)))
                        .then(ClientCommands.argument("runs", IntegerArgumentType.integer(1))
                                .executes(c -> run(() -> Macro.start(IntegerArgumentType.getInteger(c, "runs"))))))
                .then(ClientCommands.literal("catalogue").executes(c -> {
                    openCatalog = true;
                    return 1;
                }))
                .then(ClientCommands.literal("stop").executes(c -> run(() -> Macro.stop("Stopped.", true))))
                .then(ClientCommands.literal("pause").executes(c -> run(Macro::togglePause)))
                .then(ClientCommands.literal("profit").executes(c -> run(() -> {
                    Bazaar.refresh();
                    showProfit = true;
                })))
                .then(ClientCommands.literal("update")
                        .executes(c -> run(() -> Updater.run(false, true)))
                        .then(ClientCommands.literal("check").executes(c -> run(() -> Updater.run(false, false)))))));
    }

    private static int run(Runnable r) {
        r.run();
        return 1;
    }

    private void tick(Minecraft mc) {
        Macro.frame();
        if (mc.player == null) return;
        var screen = mc.gui.screen();
        if (openScreen || openCatalog) {
            if (screen == null) {
                mc.gui.setScreen(openCatalog ? new CatalogScreen() : new BookScreen());
                openScreen = openCatalog = false;
            } else if (!(screen instanceof ChatScreen)) {
                openScreen = openCatalog = false;
            }
        }
        if (showProfit && Bazaar.ready()) {
            showProfit = false;
            printProfit();
        }
        // END / HOME read straight from the keyboard so they also work inside chest menus
        if (!(screen instanceof ChatScreen)) {
            boolean end = InputConstants.isKeyDown(InputConstants.KEY_END);
            boolean home = InputConstants.isKeyDown(InputConstants.KEY_HOME);
            if (end && !endWasDown && Macro.running()) Macro.stop("Stopped (END).", true);
            if (home && !homeWasDown) Macro.togglePause();
            endWasDown = end;
            homeWasDown = home;
        }
    }

    private static void printProfit() {
        Config c = Config.I;
        if (c.enchant.isEmpty()) {
            Macro.say("§cPick a book in /bookmacro first.");
            return;
        }
        int shown = 0;
        for (int lvl = 1; lvl <= 10; lvl++) {
            Bazaar.Craft cr = Bazaar.craft(lvl);
            if (cr == null) continue;
            shown++;
            Macro.say("§6" + c.enchant + " " + Books.roman(cr.from()) + "→" + Books.roman(Math.min(10, cr.to()))
                    + "§7: cost " + Books.coins(cr.cost()) + ", sells " + Books.coins(cr.value())
                    + (cr.profit() >= 0 ? " §a= " : " §c= ") + Books.coins(cr.profit()));
        }
        if (shown == 0) Macro.say("§cNo Bazaar prices for " + c.enchant + ".");
    }

    private static void hud(GuiGraphicsExtractor g, DeltaTracker dt) {
        Macro.frame();
        if (!Macro.running() || !Config.I.hud) return;
        Ui.alpha = 1f;
        String a = "§dBook Combiner §7" + (Macro.paused() ? "§e(paused)" : Macro.status);
        String b = "§f" + Macro.made() + " books §7| §6" + Books.coins(Macro.coins()) + " §7| "
                + Books.coins(Macro.coins() / Macro.hours()) + "/h";
        int w = Math.max(Ui.tw(a), Ui.tw(b)) + 12;
        Ui.rr(g, 4, 4, w, 28, 4, 0xB0101218);
        Ui.textShadow(g, a, 10, 8, 0xFFFFFFFF);
        Ui.textShadow(g, b, 10, 19, 0xFFFFFFFF);
    }
}
