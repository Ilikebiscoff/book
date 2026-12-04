package com.nablzz.bookcombiner;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hypixel's public Bazaar API (no key). Fetched + parsed on a background thread, at most once a minute.
 *
 * <p>Bazaar quick_status fields: {@code buyPrice/buyVolume/buyMovingWeek} describe the SELL OFFERS (what you
 * insta-buy from: price, items in stock, items insta-bought this week); {@code sellPrice/sellVolume/sellMovingWeek}
 * describe the BUY ORDERS (what you insta-sell into: price, items wanted, items insta-sold this week).
 */
public final class Bazaar {
    private Bazaar() {}

    private static final String URL = "https://api.hypixel.net/v2/skyblock/bazaar";
    private static final Pattern BOOK_ID = Pattern.compile("^ENCHANTMENT_(.+)_(\\d+)$");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile Map<String, Quote> quotes; // product id -> quote
    private static volatile long fetchedAt;
    public static volatile String error = "";

    /** One product's numbers. */
    public record Quote(double buyPrice, long stock, long instaBuysWeek, double sellPrice, long demand, long instaSellsWeek) {}

    /** One run (n books of {@code from} -> one book of {@code to}) priced in the current price mode. */
    public record Craft(String enchant, int from, int to, double cost, double value, double profit,
                        long inStock, double inPerDay, long outDemand, double outPerDay) {
        public double roi() {
            return cost > 0 ? profit / cost * 100 : 0;
        }

        /** Runs per day the market can absorb: limited by input buys and output sells. */
        public double runsPerDay(int n) {
            return Math.min(inPerDay / n, outPerDay);
        }

        public double profitPerDay(int n) {
            return Math.max(0, profit) * runsPerDay(n);
        }
    }

    public static void refresh() {
        if (System.currentTimeMillis() - fetchedAt < 60_000 || !busy.compareAndSet(false, true)) return;
        HttpRequest req = HttpRequest.newBuilder(URI.create(URL)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", "book-combiner").GET().build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, ex) -> {
            try {
                if (ex != null) error = "Bazaar: " + ex.getMessage();
                else if (res.statusCode() != 200) error = "Bazaar answered HTTP " + res.statusCode();
                else {
                    JsonObject products = JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonObject("products");
                    Map<String, Quote> m = new HashMap<>();
                    for (var e : products.entrySet()) {
                        if (!e.getKey().startsWith("ENCHANTMENT_")) continue; // only books
                        JsonObject q = e.getValue().getAsJsonObject().getAsJsonObject("quick_status");
                        m.put(e.getKey(), new Quote(q.get("buyPrice").getAsDouble(), q.get("buyVolume").getAsLong(),
                                q.get("buyMovingWeek").getAsLong(), q.get("sellPrice").getAsDouble(),
                                q.get("sellVolume").getAsLong(), q.get("sellMovingWeek").getAsLong()));
                    }
                    quotes = m;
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
        return quotes != null;
    }

    public static String id(String enchant, int lvl) {
        return "ENCHANTMENT_" + enchant.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_") + "_" + lvl;
    }

    /** Profit of one run of the selected book starting at {@code lvl}, or null if unpriced. */
    public static Craft craft(int lvl) {
        return craft(Config.I.enchant, lvl);
    }

    public static Craft craft(String enchant, int lvl) {
        Map<String, Quote> q = quotes;
        if (q == null || enchant.isEmpty()) return null;
        Config c = Config.I;
        int n = c.booksPerRun, to = lvl + Books.steps(n);
        Quote in = q.get(id(enchant, lvl)), out = q.get(id(enchant, to));
        if (in == null || out == null) return null;
        // instant: insta-buy the inputs, insta-sell the result. orders: buy order / sell offer prices.
        double buy = c.useOrders ? in.sellPrice() : in.buyPrice();
        double sell = c.useOrders ? out.buyPrice() : out.sellPrice();
        if (buy <= 0 || sell <= 0) return null;
        double cost = buy * n, value = sell * (1 - c.taxPct / 100.0);
        return new Craft(enchant, lvl, to, cost, value, value - cost,
                in.stock(), in.instaBuysWeek() / 7.0, out.demand(), out.instaSellsWeek() / 7.0);
    }

    /** Every book + level on the Bazaar that can be combined, filtered and sorted by the catalogue settings. */
    public static List<Craft> catalogue() {
        Map<String, Quote> q = quotes;
        List<Craft> out = new ArrayList<>();
        if (q == null) return out;
        Config c = Config.I;
        for (String id : q.keySet()) {
            Matcher m = BOOK_ID.matcher(id);
            if (!m.matches()) continue;
            String name = Config.titleCase(m.group(1).replace('_', ' '));
            Craft cr = craft(name, Integer.parseInt(m.group(2)));
            if (cr == null) continue;
            if (c.catHideLoss && cr.profit() <= 0) continue;
            if (cr.inStock() < c.catMinStock || cr.outPerDay() < c.catMinDaily) continue;
            out.add(cr);
        }
        int n = c.booksPerRun;
        Comparator<Craft> by = switch (SORTS[Math.floorMod(c.catSort, SORTS.length)]) {
            case "Profit/day" -> Comparator.comparingDouble(cr -> cr.profitPerDay(n));
            case "ROI %" -> Comparator.comparingDouble(Craft::roi);
            case "Stock" -> Comparator.comparingDouble(Craft::inStock);
            case "Sells/day" -> Comparator.comparingDouble(Craft::outPerDay);
            default -> Comparator.comparingDouble(Craft::profit);
        };
        out.sort(by.reversed());
        return out;
    }

    public static final String[] SORTS = {"Profit", "Profit/day", "ROI %", "Stock", "Sells/day"};
}
