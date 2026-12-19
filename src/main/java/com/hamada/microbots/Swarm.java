package com.hamada.microbots;

import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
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
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

public class Swarm {
    public static final int COUNT = 300;
    private static final int PEN_BOTS = 40;      // bots that form the pen itself
    private static final double STEP = 0.12;     // distance between drawn points

    private enum Mode { NORMAL, DRAWING, SKETCH }

    private static final DustParticleEffect DARK = new DustParticleEffect(0x2A2A2A, 0.8f);
    private static final DustParticleEffect LIGHT = new DustParticleEffect(0x8A8A8A, 0.6f);
    private static final DustParticleEffect GLOW = new DustParticleEffect(0x44E0FF, 0.7f);

    private final double[] x = new double[COUNT];
    private final double[] y = new double[COUNT];
    private final double[] z = new double[COUNT];
    private boolean placed;

    private Shape shape = Shape.CLOUD;
    private Mode mode = Mode.NORMAL;
    private long tick;

    // Strike
    private LivingEntity target;
    private int strikeLeft;

    // Drawing: bot i is responsible for point i (ring buffer, oldest points get recycled)
    private final Vec3d[] pts = new Vec3d[COUNT];
    private int total;
    private Vec3d lastPt;
    private long lastToggle = -100;

    // Bridge
    private final ArrayDeque<BlockPos> pending = new ArrayDeque<>();
    private final Map<BlockPos, Long> placedBlocks = new HashMap<>();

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
            p.sendMessage(Text.literal("✅ القلم اتشال. اكتب «مسح» لو عايز تمسح الرسمة"), true);
            w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.2f);
        } else {
            mode = Mode.DRAWING;
            lastPt = null; // new stroke, don't connect to the old one
            shape = Shape.CLOUD;
            target = null;
            p.sendMessage(Text.literal("✏️ القلم ظهر! بص حواليك وارسم. كليك تاني بالقلم عشان توقف"), true);
            w.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.8f, 1.8f);
        }
    }

    public void clearDrawing(ServerPlayerEntity p) {
        total = 0;
        lastPt = null;
        mode = Mode.NORMAL;
        shape = Shape.CLOUD;
        p.sendMessage(Text.literal("🧹 الرسمة اتمسحت"), true);
    }

    public void tick(ServerPlayerEntity p) {
        ServerWorld w = p.getEntityWorld();
        tick++;

        Vec3d feet = new Vec3d(p.getX(), p.getY(), p.getZ());
        Vec3d look = p.getRotationVec(1.0f);
        Vec3d fwd = new Vec3d(look.x, 0, look.z);
        fwd = fwd.lengthSquared() < 1e-4 ? new Vec3d(0, 0, 1) : fwd.normalize();
        Vec3d right = new Vec3d(-fwd.z, 0, fwd.x);

        // Strike logic
        Vec3d strikePos = null;
        if (shape == Shape.STRIKE) {
            if (target == null || !target.isAlive() || --strikeLeft <= 0) {
                shape = Shape.CLOUD;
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
        if (mode == Mode.DRAWING) {
            cursor = cursorPos(p, look);
            addPoints(cursor);
            w.spawnParticles(ParticleTypes.END_ROD, cursor.x, cursor.y, cursor.z, 1, 0.02, 0.02, 0.02, 0.0);
        }

        // Place bots on first tick (or after a big teleport)
        if (placed) {
            double dx = x[0] - feet.x, dy = y[0] - feet.y, dz = z[0] - feet.z;
            if (mode == Mode.NORMAL && dx * dx + dy * dy + dz * dz > 900) placed = false;
        }
        if (!placed) {
            for (int i = 0; i < COUNT; i++) {
                x[i] = feet.x + (p.getRandom().nextDouble() - 0.5) * 0.6;
                y[i] = feet.y + 1.0 + p.getRandom().nextDouble() * 0.6;
                z[i] = feet.z + (p.getRandom().nextDouble() - 0.5) * 0.6;
            }
            placed = true;
        }

        // Move + render
        int used = Math.min(total, COUNT);
        for (int i = 0; i < COUNT; i++) {
            Vec3d t;
            double k;
            boolean drawn = false;

            if (mode != Mode.NORMAL && i < used) {
                double sh = 0.02 * Math.sin(tick * 0.2 + i);
                t = pts[i].add(sh, sh * 0.7, -sh);
                k = 0.4;
                drawn = true;
            } else if (mode == Mode.DRAWING && cursor != null && (i - used) < PEN_BOTS) {
                t = penPoint(i - used, cursor, right);
                k = 0.45;
            } else if (mode != Mode.NORMAL) {
                t = Shape.CLOUD.target(i, COUNT, feet, fwd, right, tick, null);
                k = 0.2;
            } else {
                t = shape.target(i, COUNT, feet, fwd, right, tick, strikePos);
                k = shape == Shape.STRIKE ? 0.35 : 0.2;
            }

            x[i] += (t.x - x[i]) * k;
            y[i] += (t.y - y[i]) * k;
            z[i] += (t.z - z[i]) * k;

            if (((i + tick) & 1) == 0) {
                DustParticleEffect fx = drawn ? GLOW : ((i & 1) == 0 ? DARK : LIGHT);
                w.spawnParticles(fx, x[i], y[i], z[i], 1, 0, 0, 0, 0);
            }
        }

        // Bridge: place real blocks a few per tick
        for (int n = 0; n < 4 && !pending.isEmpty(); n++) {
            BlockPos b = pending.poll();
            if (w.getBlockState(b).isAir()) {
                w.setBlockState(b, Blocks.GRAY_CONCRETE.getDefaultState());
                placedBlocks.put(b, tick + 200);
                w.spawnParticles(DARK, b.getX() + 0.5, b.getY() + 1.0, b.getZ() + 0.5, 6, 0.3, 0.1, 0.3, 0);
                if (n == 0) w.playSound(null, b, SoundEvents.BLOCK_NETHERITE_BLOCK_PLACE, SoundCategory.BLOCKS, 0.5f, 1.5f);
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

    /** Removes any bridge blocks that are still placed (used on logout / device removal). */
    public void cleanup(ServerWorld w) {
        pending.clear();
        for (BlockPos b : placedBlocks.keySet()) {
            if (w.getBlockState(b).isOf(Blocks.GRAY_CONCRETE)) {
                w.setBlockState(b, Blocks.AIR.getDefaultState());
            }
        }
        placedBlocks.clear();
    }

    // ---- drawing helpers ----

    /** Pen tip: sticks to the surface you look at (draw on walls), otherwise floats 4 blocks ahead. */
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
        for (int n = 0; n < 8; n++) {
            Vec3d d = cursor.subtract(lastPt);
            double len = d.length();
            if (len < STEP) break;
            lastPt = lastPt.add(d.multiply(STEP / len));
            push(lastPt);
        }
    }

    private void push(Vec3d v) {
        pts[total % COUNT] = v;
        total++;
    }

    /** A little pen made of bots: a slanted body plus a glowing tip. */
    private Vec3d penPoint(int j, Vec3d cursor, Vec3d right) {
        int body = 28;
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
