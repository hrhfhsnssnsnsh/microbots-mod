package com.hamada.microbots;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.command.CommandSource;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

public class Microbots implements ModInitializer {
    public static final String MICROBOT_NAME = "Microbot";
    public static final String HEADBAND_NAME = "Neuro-Headband";
    public static final String WAND_NAME = "Neuro-Wand";

    private static final Map<UUID, Swarm> SWARMS = new HashMap<>();
    private static final Set<UUID> LINKED = new HashSet<>();
    private static final Map<UUID, Integer> LAST_USE = new HashMap<>();

    @Override
    public void onInitialize() {
        // /mb give  |  /mb <shape or draw or clear>
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("mb")
                        .then(CommandManager.literal("give").executes(ctx -> {
                            give(ctx.getSource().getPlayerOrThrow());
                            return 1;
                        }))
                        .then(CommandManager.argument("shape", StringArgumentType.word())
                                .suggests((c, b) -> CommandSource.suggestMatching(Shape.names(), b))
                                .executes(ctx -> {
                                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                                    handleThought(p, StringArgumentType.getString(ctx, "shape"));
                                    return 1;
                                }))));

        // Right-click: Microbot = deploy, Headband = link/unlink, Wand = pen down/up
        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack st = player.getStackInHand(hand);
            boolean mb = isMicrobot(st);
            boolean hb = isHeadband(st);
            boolean wd = isWand(st);
            if (!mb && !hb && !wd) return ActionResult.PASS;

            if (!world.isClient() && player instanceof ServerPlayerEntity sp) {
                int now = sp.getEntityWorld().getServer().getTicks();
                Integer last = LAST_USE.get(sp.getUuid());
                if (last != null && now - last < 8) return ActionResult.SUCCESS;
                LAST_USE.put(sp.getUuid(), now);

                if (mb) deploy(sp, st);
                else if (hb) toggleLink(sp);
                else useWand(sp);
            }
            return ActionResult.SUCCESS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            int now = server.getTicks();
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                UUID id = p.getUuid();
                boolean linked = LINKED.contains(id);

                // Losing the headband breaks the link
                if (linked && now % 10 == 0 && !carries(p, Microbots::isHeadband)) {
                    LINKED.remove(id);
                    linked = false;
                    p.sendMessage(Text.literal("🧠 الجهاز وقع منك، الربط اتقطع"), true);
                }
                if (linked && now % 3 == 0) Swarm.headbandFx(p);

                Swarm s = SWARMS.get(id);
                if (s != null) {
                    s.tick(p);
                    if (linked && !s.isDrawing() && isWand(p.getMainHandStack())) s.showCursor(p);
                }
            }
        });

        // Chat = thoughts. When linked, what you type controls the swarm.
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            UUID id = sender.getUuid();
            if (!SWARMS.containsKey(id) || !LINKED.contains(id)) return true;
            String text = message.getSignedContent();
            if (Shape.fromText(text) == null) return true; // normal chat
            handleThought(sender, text);
            return false; // keep it private, it's a thought
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUuid();
            LINKED.remove(id);
            LAST_USE.remove(id);
            Swarm s = SWARMS.remove(id);
            if (s != null) s.cleanup(handler.getPlayer().getEntityWorld());
        });
    }

    // ---- item actions ----

    private static void deploy(ServerPlayerEntity sp, ItemStack st) {
        Swarm s = SWARMS.computeIfAbsent(sp.getUuid(), k -> new Swarm());
        if (s.deploy(sp, Swarm.PER_ITEM)) {
            if (!sp.isCreative()) st.decrement(1);
        } else {
            sp.sendMessage(Text.literal("السرب كامل (" + Swarm.MAX + ")"), true);
        }
    }

    private static void toggleLink(ServerPlayerEntity sp) {
        UUID id = sp.getUuid();
        if (LINKED.remove(id)) {
            Swarm s = SWARMS.get(id);
            if (s != null && s.isDrawing()) s.toggleDrawing(sp);
            sp.sendMessage(Text.literal("🧠 الجهاز اتفصل"), true);
        } else {
            LINKED.add(id);
            sp.sendMessage(Text.literal("🧠 الجهاز اتربط بدماغك! اكتب أفكارك في الشات: wall / wings / bridge / attack / tornado / shield / follow"), false);
        }
    }

    private static void useWand(ServerPlayerEntity sp) {
        UUID id = sp.getUuid();
        Swarm s = SWARMS.get(id);
        if (!LINKED.contains(id)) {
            sp.sendMessage(Text.literal("اربط الجهاز الأول: كليك يمين بالـ Neuro-Headband"), true);
        } else if (s == null) {
            sp.sendMessage(Text.literal("انشر الميكروبوتس الأول: كليك يمين بالميكروبوت"), true);
        } else {
            s.toggleDrawing(sp);
        }
    }

    private static void handleThought(ServerPlayerEntity p, String text) {
        UUID id = p.getUuid();
        Swarm s = SWARMS.get(id);
        if (s == null) {
            p.sendMessage(Text.literal("انشر الميكروبوتس الأول: كليك يمين بالميكروبوت"), true);
            return;
        }
        if (!LINKED.contains(id)) {
            p.sendMessage(Text.literal("اربط الجهاز الأول: كليك يمين بالـ Neuro-Headband"), true);
            return;
        }
        Shape shape = Shape.fromText(text);
        if (shape == null) {
            p.sendMessage(Text.literal("الجهاز مفهمش فكرتك 🤔"), true);
            return;
        }
        switch (shape) {
            case DRAW -> s.toggleDrawing(p);
            case CLEAR -> s.clearDrawing(p);
            default -> s.setShape(p, shape);
        }
    }

    // ---- items ----

    private static void give(ServerPlayerEntity p) {
        p.giveItemStack(make(Items.IRON_NUGGET, MICROBOT_NAME, "microbot", 10, Formatting.GRAY));
        p.giveItemStack(make(Items.NAUTILUS_SHELL, HEADBAND_NAME, "headband", 1, Formatting.AQUA));
        p.giveItemStack(make(Items.STICK, WAND_NAME, "wand", 1, Formatting.YELLOW));
    }

    private static ItemStack make(Item base, String name, String model, int count, Formatting color) {
        ItemStack st = new ItemStack(base, count);
        st.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal(name).styled(s -> s.withItalic(false).withColor(color)));
        st.set(DataComponentTypes.ITEM_MODEL, Identifier.of("microbots", model));
        return st;
    }

    private static boolean carries(ServerPlayerEntity p, Predicate<ItemStack> test) {
        for (int i = 0; i < p.getInventory().size(); i++) {
            if (test.test(p.getInventory().getStack(i))) return true;
        }
        return false;
    }

    private static boolean isMicrobot(ItemStack st) {
        return st.isOf(Items.IRON_NUGGET) && st.getName().getString().equals(MICROBOT_NAME);
    }

    private static boolean isHeadband(ItemStack st) {
        return st.isOf(Items.NAUTILUS_SHELL) && st.getName().getString().equals(HEADBAND_NAME);
    }

    private static boolean isWand(ItemStack st) {
        return st.isOf(Items.STICK) && st.getName().getString().equals(WAND_NAME);
    }
}
