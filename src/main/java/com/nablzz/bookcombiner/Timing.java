package com.nablzz.bookcombiner;

/**
 * Self-learning timing. Every step the server has to answer (menu opens, combine preview, combine result) is
 * timed; a running average of those times is "ping" and sets the timeouts and retry speed. The wait between the
 * preview appearing and clicking the anvil is learned too: a combine click the server ignored pushes it up,
 * a clean first-try combine pulls it back down. Learned values are saved so the next session starts tuned.
 */
public final class Timing {
    private Timing() {}

    private static double ping = -1;
    private static int samples;

    public static boolean auto() {
        return Config.I.autoTiming;
    }

    /** Server round trip of one step, in ms. */
    public static void sample(long ms) {
        if (ms <= 0 || ms > 5000) return;
        if (ping < 0) ping = Config.I.learnedPingMs > 0 ? Config.I.learnedPingMs : ms;
        ping = ping * 0.8 + ms * 0.2; // smooth out spikes
        if (++samples % 10 == 0) {
            Config.I.learnedPingMs = (int) ping;
            Config.save();
        }
    }

    public static int ping() {
        if (ping > 0) return (int) ping;
        return Config.I.learnedPingMs > 0 ? Config.I.learnedPingMs : 150;
    }

    /** How long to wait for the server before retrying / giving up. */
    public static long serverTimeout() {
        if (!auto()) return Config.I.timeoutMs;
        return clamp(ping() * 4L + 400, 800, Config.I.timeoutMs);
    }

    /** How soon to click the anvil again if the server ignored the click. */
    public static long anvilRetry() {
        return auto() ? clamp(ping() * 3L + 250, 400, 1500) : 1500;
    }

    /** Extra wait after the preview appears before clicking the anvil. */
    public static long combineDelay() {
        return Config.I.combineDelayMs + (auto() ? Config.I.learnedDelayMs : 0);
    }

    /** Called after each combine with the number of re-clicks it needed. */
    public static void combineDone(int retriesUsed) {
        if (!auto()) return;
        Config c = Config.I;
        if (retriesUsed > 0) c.learnedDelayMs = (int) Math.min(800, c.learnedDelayMs + 25L * retriesUsed);
        else {
            c.learnedDelayMs = Math.max(0, c.learnedDelayMs - 5);
            c.learnedGapMs = Math.max(0, c.learnedGapMs - 1); // creep back towards full speed
        }
    }

    /** Extra wait added to every click, learned from Hypixel's "Slow down" message. */
    public static int extraGap() {
        return auto() ? Config.I.learnedGapMs : 0;
    }

    /** Hypixel rejected clicks for being too fast: click slower and wait longer before combining. */
    public static void slowedDown() {
        Config c = Config.I;
        c.learnedGapMs = Math.min(300, c.learnedGapMs + 25);
        c.learnedDelayMs = Math.min(800, c.learnedDelayMs + 50);
        Config.save();
    }

    public static String describe() {
        return auto() ? "ping ~" + ping() + " ms, learned delay " + Config.I.learnedDelayMs + " ms, +" + Config.I.learnedGapMs + " ms/click" : "manual timing";
    }

    private static long clamp(long v, long lo, long hi) {
        return Math.max(lo, Math.min(Math.max(lo, hi), v));
    }
}
