package com.nablzz.bookcombiner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Smooth turns: ease-out cubic from the current view to the middle of a block, updated every frame. */
public final class Aim {
    private Aim() {}

    private static float sy, sp, dy, dp;
    private static long t0, dur;
    private static boolean active;

    public static void turnTo(BlockPos pos, int ms) {
        var p = Minecraft.getInstance().player;
        double dx = pos.getX() + 0.5 - p.getX();
        double dyB = pos.getY() + 0.5 - p.getEyeY();
        double dz = pos.getZ() + 0.5 - p.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dyB, Math.sqrt(dx * dx + dz * dz)));
        sy = p.getYRot();
        sp = p.getXRot();
        dy = Mth.wrapDegrees(yaw - sy);
        dp = pitch - sp;
        dur = Math.abs(dy) + Math.abs(dp) < 25 ? ms / 2 : ms; // small corrections are quicker
        t0 = System.currentTimeMillis();
        active = true;
    }

    /** Call every frame. */
    public static void update() {
        if (!active) return;
        var p = Minecraft.getInstance().player;
        if (p == null) {
            active = false;
            return;
        }
        float k = Math.min(1f, (System.currentTimeMillis() - t0) / (float) Math.max(1, dur));
        float e = 1f - (1f - k) * (1f - k) * (1f - k);
        p.setYRot(sy + dy * e);
        p.setXRot(Mth.clamp(sp + dp * e, -90f, 90f));
        if (k >= 1f) active = false;
    }

    public static boolean turning() {
        return active;
    }

    public static void cancel() {
        active = false;
    }

    /** Crosshair is on {@code pos} (or the other half of a double chest next to it). */
    public static BlockHitResult lookingAt(BlockPos pos) {
        if (active) return null;
        HitResult h = Minecraft.getInstance().hitResult;
        if (!(h instanceof BlockHitResult b) || h.getType() != HitResult.Type.BLOCK) return null;
        BlockPos at = b.getBlockPos();
        boolean ok = at.equals(pos) || (at.getY() == pos.getY()
                && Math.abs(at.getX() - pos.getX()) + Math.abs(at.getZ() - pos.getZ()) == 1);
        return ok ? b : null;
    }
}
