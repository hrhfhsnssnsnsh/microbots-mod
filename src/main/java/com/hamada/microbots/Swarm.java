package com.hamada.microbots;

import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

public class Swarm {
    public static final int MAX = 300;        // max bots per player
    public static final int PER_ITEM = 30;    // bots released by one Microbot item
    private static final double STEP = 0.12;  // distance between drawn points
    private static final int HIST = 120;      // path history length (ticks)

    private enum Mode { NORMAL, DRAWING, SKETCH }

    private static final DustParticleEffect DARK = new DustParticleEffect(0x2A2A2A, 0.8f);
    private static final DustParticleEffect LIGHT = new DustParticleEffect(0x8A8A8A, 0.6f);
    private static final DustParticleEffect GLOW = new DustParticleEffect(0x44E0FF, 0.7f);
    private static final DustParticleEffect WHITE = new DustParticleEffect(0xFFFFFF, 0.6f);
    private static final DustParticleEffect BAND = new DustParticleEffect(0x1B1B1B, 0.5f);
    private static final DustParticleEffect DOT = new DustParticleEffect(0x44E0FF, 1.0f);

    private final double[] x = new double[MAX];
    private final double[] y = new double[MAX];
    private final double[] z = new double[MAX];
    private int botCount;

    private Shape shape = Shape.FOLLOW;
    private Mode mode = Mode.NORMAL;
    private long tick;

    // Following: where the player has been
    private final Vec3d[] hist = new Vec3d[HIST];
    private int hHead;
    private boolean histInit;

    // Falling rescue
    private double lastY = Double.NaN;
    private long catchUntil;

    // Strike
    private LivingEntity target;
    private int strikeLeft;

    // Drawing: bot i is responsible for point i (ring buffer, oldest points get recycled)
    private final Vec3d[] pts = new Vec3d[MAX];
    private int total;
    private Vec3d lastPt;
    private long lastToggle = -100;

    // Bridge
    private final ArrayDeque<BlockPos> pending = new ArrayDeque<>();
    private final Map<BlockPos, Long> placedBlocks = new HashMap<>();

    private static double frac(double v) {
        return v - Math.floor(v);
    }

    public int getBotCount() {
        return botCount;
    }

    public boolean isDrawing() {
        return mode == Mode.DRAWING;
    }

    /** Releases bots from a Microbot item. Returns false if the swarm is already full. */
    public boolean deploy(ServerPlayerEntity p, int k) {
        if (botCount >= MAX) return false;
        int add = Math.min(k, MAX - botCount);
        Vec3d look = p.getRotationVec(1.0f);
        for (int i = botCount; i < botCount + add; i++) {
            x[i] = p.getX() + look.x * 0.6 + (p.getRandom().nextDouble() - 0.5) * 0.3;
            y[i] = p.getEyeY() - 0.5 + (p.getRandom().nextDouble() - 0.5) * 0.3;
            z[i] = p.getZ() + look.z * 0.6 + (p.getRandom().nextDouble() - 0.5) * 0.3;
        }
        botCount += add;
        ServerWorld w = p.getEntityWorld();
        w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.5f);
        p.sendMessage(Text.literal("🤖 الميكروبوتس: " + botCount + " / " + MAX), true);
        return true;
    }

    public void setShape(ServerPlayerEntity p, Shape s) {
        ServerWorld w = p.getEntityWorld();

        if (s == Shape.STRIKE) {
            target = findTarget(p, w);
            if (target == null) {
                p.sendMessage(Text.literal("مفيش هدف قدامك"), true);
                return;
            }
            strikeLeft = 100;
        }
        if (s == Shape.BRIDGE) queueBridge(p);

        shape = s;
        mode = Mode.NORMAL;
        total = 0;
        lastPt = null;
        w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_BEACON_ACTIVATE, SoundCategory.PLAYERS, 0.6f, 2.0f);
        p.sendMessage(Text.literal("🧠 " + s.label), true);
    }

    /** Pen down / pen up. Strokes are kept between toggles until cleared. */
    public void toggleDrawing(ServerPlayerEntity p) {
        if (tick - lastToggle < 10) return;
        lastToggle = tick;
        ServerWorld w = p.getEntityWorld();

        if (mode == Mode.DRAWING) {
            mode = total > 0 ? Mode.SKETCH : Mode.NORMAL;
            p.sendMessage(Text.literal("✅ الرسم وقف. اكتب «مسح» لو عايز تمسح الرسمة"), true);
            w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.2f);
        } else {
            mode = Mode.DRAWING;
            lastPt = null; // new stroke, don't connect to the old one
            shape = Shape.FOLLOW;
            target = null;
            p.sendMessage(Text.literal("✏️ الماوس ظهر! بص حواليك وارسم. كليك تاني بالعصاية عشان توقف"), true);
            w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.8f);
        }
    }

    public void clearDrawing(ServerPlayerEntity p) {
        total = 0;
        lastPt = null;
        mode = Mode.NORMAL;
        shape = Shape.FOLLOW;
        p.sendMessage(Text.literal("🧹 الرسمة اتمسحت"), true);
    }

    public void tick(ServerPlayerEntity p) {
        ServerWorld w = p.getEntityWorld();
        tick++;
        int n = botCount;
        if (n <= 0) return;

        Vec3d feet = new Vec3d(p.getX(), p.getY(), p.getZ());
        Vec3d look = p.getRotationVec(1.0f);
        Vec3d fwd = new Vec3d(look.x, 0, look.z);
        fwd = fwd.lengthSquared() < 1e-4 ? new Vec3d(0, 0, 1) : fwd.normalize();
        Vec3d right = new Vec3d(-fwd.z, 0, fwd.x);

        // Remember where the player has been (the swarm follows this trail)
        if (!histInit) {
            Arrays.fill(hist, feet);
            histInit = true;
        }
        hHead = (hHead + 1) % HIST;
        hist[hHead] = feet;

        // Falling rescue
        if (Double.isNaN(lastY)) lastY = p.getY();
        double dy = lastY - p.getY();
        lastY = p.getY();
        if (!p.isOnGround() && dy > 0.5 && !p.isTouchingWater() && !p.isCreative() && !p.isSpectator()) {
            catchUntil = tick + 12;
        }
        boolean catching = tick < catchUntil && !p.isOnGround();
        if (catching) {
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOW_FALLING, 30, 0, false, false, false));
        }

        // Boat in water
        boolean boating = !catching && mode == Mode.NORMAL && p.isTouchingWater()
                && (shape == Shape.FOLLOW || shape == Shape.CLOUD);
        double surf = 0;
        if (boating) {
            surf = surfaceY(w, p);
            p.addStatusEffect(new StatusEffectInstance(StatusEffects.DOLPHINS_GRACE, 10, 1, false, false, false));
            if (p.isSubmergedInWater()) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.LEVITATION, 4, 1, false, false, false));
            }
        }

        // Strike logic
        Vec3d strikePos = null;
        if (shape == Shape.STRIKE) {
            if (target == null || !target.isAlive() || --strikeLeft <= 0) {
                shape = Shape.FOLLOW;
                target = null;
            } else {
                strikePos = new Vec3d(target.getX(), target.getY() + target.getHeight() / 2, target.getZ());
                if (tick % 10 == 0) {
                    target.damage(w, w.getDamageSources().playerAttack(p), 2.0f);
                }
            }
        }

        // Drawing: where the pen tip is, and lay down points along the way
        Vec3d cursor = null;
        if (mode == Mode.DRAWING && !catching) {
            cursor = cursorPos(p, look);
            addPoints(cursor);
            w.spawnParticles(ParticleTypes.END_ROD, cursor.x, cursor.y, cursor.z, 1, 0.02, 0.02, 0.02, 0.0);
        }

        // If the player teleported far away, bring the swarm along
        double ddx = x[0] - feet.x, ddy = y[0] - feet.y, ddz = z[0] - feet.z;
        if (mode == Mode.NORMAL && ddx * ddx + ddy * ddy + ddz * ddz > 900) {
            for (int i = 0; i < n; i++) {
                x[i] = feet.x + (p.getRandom().nextDouble() - 0.5) * 0.6;
                y[i] = feet.y + 0.5 + p.getRandom().nextDouble() * 0.6;
                z[i] = feet.z + (p.getRandom().nextDouble() - 0.5) * 0.6;
            }
        }

        // Move + render
        int used = Math.min(total, n);
        int penN = Math.min(40, Math.max(6, n / 4));
        for (int i = 0; i < n; i++) {
            Vec3d t;
            double k;
            DustParticleEffect fx = null;

            if (catching) {
                t = catchTarget(i, n, feet);
                k = 0.4;
            } else if (mode != Mode.NORMAL && i < used && pts[i] != null) {
                double sh = 0.02 * Math.sin(tick * 0.2 + i);
                t = pts[i].add(sh, sh * 0.7, -sh);
                k = 0.4;
                int age = Math.floorMod(total - 1 - i, n);
                fx = age < 20 ? WHITE : GLOW; // fresh strokes are white, then the bots "fill" them
            } else if (mode == Mode.DRAWING && cursor != null && (i - used) < penN) {
                t = penPoint(i - used, penN, cursor, right);
                k = 0.45;
            } else if (mode != Mode.NORMAL) {
                t = followTarget(i, fwd, right);
                k = 0.25;
            } else if (boating) {
                t = boatTarget(i, n, feet, surf, fwd, right);
                k = 0.3;
            } else if (shape == Shape.FOLLOW) {
                t = followTarget(i, fwd, right);
                k = 0.25;
            } else {
                t = shape.target(i, n, feet, fwd, right, tick, strikePos);
                k = shape == Shape.STRIKE ? 0.35 : 0.2;
            }

            x[i] += (t.x - x[i]) * k;
            y[i] += (t.y - y[i]) * k;
            z[i] += (t.z - z[i]) * k;

            if (((i + tick) & 1) == 0) {
                DustParticleEffect e = fx != null ? fx : ((i & 1) == 0 ? DARK : LIGHT);
                w.spawnParticles(e, x[i], y[i], z[i], 1, 0, 0, 0, 0);
            }
        }

        // Bridge: place real blocks a few per tick
        for (int q = 0; q < 4 && !pending.isEmpty(); q++) {
            BlockPos b = pending.poll();
            if (w.getBlockState(b).isAir()) {
                w.setBlockState(b, Blocks.GRAY_CONCRETE.getDefaultState());
                placedBlocks.put(b, tick + 200);
                w.spawnParticles(DARK, b.getX() + 0.5, b.getY() + 1.0, b.getZ() + 0.5, 6, 0.3, 0.1, 0.3, 0);
                if (q == 0) w.playSound(null, b, SoundEvents.BLOCK_NETHERITE_BLOCK_PLACE, SoundCategory.BLOCKS, 0.5f, 1.5f);
            }
        }
        Iterator<Map.Entry<BlockPos, Long>> it = placedBlocks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Long> e = it.next();
            if (tick >= e.getValue()) {
                if (w.getBlockState(e.getKey()).isOf(Blocks.GRAY_CONCRETE)) {
                    w.setBlockState(e.getKey(), Blocks.AIR.getDefaultState());
                }
                it.remove();
            }
        }
    }

    /** The "mouse pointer": a small pulsing white ring where the wand points. */
    public void showCursor(ServerPlayerEntity p) {
        ServerWorld w = p.getEntityWorld();
        Vec3d c = cursorPos(p, p.getRotationVec(1.0f));
        double r = 0.07 + 0.02 * Math.sin(tick * 0.3);
        for (int k = 0; k < 6; k++) {
            double a = k * Math.PI / 3 + tick * 0.1;
            w.spawnParticles(WHITE, c.x + Math.cos(a) * r, c.y + Math.sin(a) * r, c.z, 1, 0, 0, 0, 0);
            w.spawnParticles(WHITE, c.x, c.y + Math.sin(a) * r, c.z + Math.cos(a) * r, 1, 0, 0, 0, 0);
        }
    }

    /** Glowing headband drawn on the player's head while linked. */
    public static void headbandFx(ServerPlayerEntity p) {
        ServerWorld w = p.getEntityWorld();
        double yaw = Math.toRadians(p.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        double cx = p.getX(), cy = p.getEyeY() + 0.18, cz = p.getZ();
        for (int k = 0; k < 14; k++) {
            double a = k * (2 * Math.PI / 14);
            w.spawnParticles(BAND, cx + Math.cos(a) * 0.34, cy, cz + Math.sin(a) * 0.34, 1, 0, 0, 0, 0);
        }
        for (int d = -1; d <= 1; d++) {
            w.spawnParticles(DOT, cx + fx * 0.35 + rx * d * 0.09, cy, cz + fz * 0.35 + rz * d * 0.09, 1, 0, 0, 0, 0);
        }
    }

    /** Removes any bridge blocks that are still placed (used on logout). */
    public void cleanup(ServerWorld w) {
        pending.clear();
        for (BlockPos b : placedBlocks.keySet()) {
            if (w.getBlockState(b).isOf(Blocks.GRAY_CONCRETE)) {
                w.setBlockState(b, Blocks.AIR.getDefaultState());
            }
        }
        placedBlocks.clear();
    }

    // ---- behaviours ----

    /** Bots crawl along the path the player just walked, like a dark ribbon. */
    private Vec3d followTarget(int i, Vec3d fwd, Vec3d right) {
        double lag = 2 + i * 0.28;
        int idx = Math.floorMod(hHead - (int) Math.round(lag), HIST);
        Vec3d base = hist[idx];
        double side = Math.sin(i * 1.7) * 0.35;
        double back = 0.6 + frac(i * 0.37) * 0.6;
        double up = 0.08 + frac(i * 0.618) * 0.3 + 0.05 * Math.sin(tick * 0.3 + i);
        return base.add(right.multiply(side)).add(fwd.multiply(-back)).add(0, up, 0);
    }

    /** A small boat hull on the water surface, with a floor inside. */
    private Vec3d boatTarget(int i, int n, Vec3d feet, double surf, Vec3d fwd, Vec3d right) {
        Vec3d c = new Vec3d(feet.x, surf, feet.z);
        int hullN = (int) (n * 0.6);
        if (i < hullN) {
            int layer = i % 2;
            int kk = i / 2;
            int m = Math.max(1, hullN / 2);
            double a = (kk + 0.5) / m * 2 * Math.PI;
            double lx = Math.cos(a) * 1.25;
            double lz = Math.sin(a) * 0.65;
            double bow = lx > 0 ? lx * 0.25 : 0;
            return c.add(fwd.multiply(lx)).add(right.multiply(lz))
                    .add(0, 0.1 + layer * 0.22 + bow + 0.03 * Math.sin(tick * 0.2 + i), 0);
        }
        int j = i - hullN;
        double a = j * 2.4;
        double r = Math.sqrt(frac(j * 0.618)) * 0.8;
        return c.add(fwd.multiply(Math.cos(a) * r * 1.4)).add(right.multiply(Math.sin(a) * r * 0.7))
                .add(0, 0.05 + 0.02 * Math.sin(tick * 0.2 + i), 0);
    }

    /** A spiral staircase of bots under a falling player. */
    private Vec3d catchTarget(int i, int n, Vec3d feet) {
        double u = (i + 0.5) / n;
        double a = u * 6 * Math.PI + tick * 0.1;
        return feet.add(Math.cos(a) * 1.5, -0.4 - u * 5.0, Math.sin(a) * 1.5);
    }

    private double surfaceY(ServerWorld w, ServerPlayerEntity p) {
        BlockPos b = p.getBlockPos();
        for (int q = 0; q < 6 && !w.getFluidState(b).isEmpty(); q++) {
            b = b.up();
        }
        return b.getY() - 0.12;
    }

    // ---- drawing helpers ----

    /** Pointer position: sticks to the surface you look at (draw on walls), otherwise floats 4 blocks ahead. */
    private Vec3d cursorPos(ServerPlayerEntity p, Vec3d look) {
        HitResult hr = p.raycast(5.0, 1.0f, false);
        if (hr.getType() == HitResult.Type.BLOCK) {
            BlockHitResult bhr = (BlockHitResult) hr;
            return hr.getPos().add(Vec3d.of(bhr.getSide().getVector()).multiply(0.12));
        }
        Vec3d eye = new Vec3d(p.getX(), p.getEyeY(), p.getZ());
        return eye.add(look.multiply(4.0));
    }

    private void addPoints(Vec3d cursor) {
        if (lastPt == null) {
            lastPt = cursor;
            push(cursor);
            return;
        }
        for (int q = 0; q < 8; q++) {
            Vec3d d = cursor.subtract(lastPt);
            double len = d.length();
            if (len < STEP) break;
            lastPt = lastPt.add(d.multiply(STEP / len));
            push(lastPt);
        }
    }

    private void push(Vec3d v) {
        pts[total % Math.max(1, botCount)] = v;
        total++;
    }

    /** A little wand made of bots: a slanted body plus a glowing tip. */
    private Vec3d penPoint(int j, int penN, Vec3d cursor, Vec3d right) {
        int body = (int) (penN * 0.7);
        if (j < body) {
            double s = (j + 0.5) / body;
            double wob = Math.sin(tick * 0.3 + j) * 0.02;
            return cursor.add(right.multiply(0.5 * s + wob)).add(0, 1.1 * s + wob, 0);
        }
        double a = j * 2.4 + tick * 0.5;
        double r = 0.12;
        return cursor.add(Math.cos(a) * r, Math.sin(a * 1.3) * r, Math.sin(a) * r);
    }

    // ---- bridge / strike helpers ----

    private void queueBridge(ServerPlayerEntity p) {
        Direction f = p.getHorizontalFacing();
        Direction r = f.rotateYClockwise();
        BlockPos base = p.getBlockPos().down();
        for (int d = 1; d <= 16; d++) {
            for (int s = -1; s <= 1; s++) {
                pending.add(base.offset(f, d).offset(r, s));
            }
        }
    }

    private LivingEntity findTarget(ServerPlayerEntity p, ServerWorld w) {
        Vec3d look = p.getRotationVec(1.0f);
        LivingEntity best = null;
        double bestDot = 0.93;
        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, p.getBoundingBox().expand(24),
                ent -> ent != p && ent.isAlive())) {
            Vec3d to = new Vec3d(e.getX() - p.getX(), e.getEyeY() - p.getEyeY(), e.getZ() - p.getZ());
            if (to.length() < 0.5) continue;
            double dot = to.normalize().dotProduct(look);
            if (dot > bestDot) {
                bestDot = dot;
                best = e;
            }
        }
        return best;
    }
}
