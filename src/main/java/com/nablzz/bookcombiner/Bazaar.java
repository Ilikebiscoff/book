package com.nablzz.bookcombiner;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hypixel's public Bazaar API (no key needed). Fetched and parsed on a background thread, refreshed at most
 * once a minute. Instant prices: cost = instant-buy (quick_status.buyPrice), value = instant-sell (sellPrice).
 */
public final class Bazaar {
    private Bazaar() {}

    private static final String URL = "https://api.hypixel.net/v2/skyblock/bazaar";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile JsonObject products;
    private static volatile long fetchedAt;
    public static volatile String error = "";

    public record Craft(double cost, double value, double profit, int from, int to) {}

    public static void refresh() {
        if (System.currentTimeMillis() - fetchedAt < 60_000 || !busy.compareAndSet(false, true)) return;
        HttpRequest req = HttpRequest.newBuilder(URI.create(URL)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", "book-combiner").GET().build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, ex) -> {
            try {
                if (ex != null) error = "Bazaar: " + ex.getMessage();
                else if (res.statusCode() != 200) error = "Bazaar answered HTTP " + res.statusCode();
                else {
                    products = JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonObject("products");
                    fetchedAt = System.currentTimeMillis();
                    error = "";
                }
            } catch (Exception e) {
                error = "Bazaar: " + e.getMessage();
            } finally {
                busy.set(false);
            }
        });
    }

    public static boolean ready() {
        return products != null;
    }

    public static Double price(String enchant, int lvl, boolean buy) {
        JsonObject p = products;
        String id = "ENCHANTMENT_" + enchant.toUpperCase(Locale.ROOT).replace(' ', '_') + "_" + lvl;
        if (p == null || !p.has(id)) return null;
        double v = p.getAsJsonObject(id).getAsJsonObject("quick_status").get(buy ? "buyPrice" : "sellPrice").getAsDouble();
        return v > 0 ? v : null;
    }

    /** Profit of one run starting at {@code lvl}, or null if either book has no Bazaar price. */
    public static Craft craft(int lvl) {
        Config c = Config.I;
        int to = lvl + Books.steps(c.booksPerRun);
        Double buy = price(c.enchant, lvl, true), sell = price(c.enchant, to, false);
        if (buy == null || sell == null) return null;
        double cost = buy * c.booksPerRun, value = sell * (1 - c.taxPct / 100.0);
        return new Craft(cost, value, value - cost, lvl, to);
    }
}
