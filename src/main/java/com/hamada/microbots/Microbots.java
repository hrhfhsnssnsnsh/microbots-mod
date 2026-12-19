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
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class Microbots implements ModInitializer {
    public static final String DEVICE_NAME = "Neuro-Transmitter";
    public static final String PEN_NAME = "Neuro-Pen";
    private static final Map<UUID, Swarm> SWARMS = new HashMap<>();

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

        // Right-click with the Neuro-Pen = pen down / pen up
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!isPen(player.getStackInHand(hand))) return ActionResult.PASS;
            if (!world.isClient() && player instanceof ServerPlayerEntity sp) {
                Swarm s = SWARMS.get(sp.getUuid());
                if (s == null) {
                    sp.sendMessage(Text.literal("ألبس الجهاز الأول: /mb give"), true);
                } else {
                    s.toggleDrawing(sp);
                }
            }
            return ActionResult.SUCCESS;
        });

        // Each tick: device on head = swarm alive
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                boolean has = hasDevice(p);
                Swarm s = SWARMS.get(p.getUuid());
                if (has && s == null) {
                    s = new Swarm();
                    SWARMS.put(p.getUuid(), s);
                    p.sendMessage(Text.literal("🤖 الميكروبوتس صحيوا! اكتب في الشات: wall / wings / bridge / attack / tornado / shield، أو كليك يمين بالقلم وارسم"), false);
                } else if (!has && s != null) {
                    s.cleanup(p.getEntityWorld());
                    SWARMS.remove(p.getUuid());
                    s = null;
                }
                if (s != null) s.tick(p);
            }
        });

        // Chat = thoughts. Wearing the device, what you type controls the swarm.
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (!SWARMS.containsKey(sender.getUuid())) return true;
            String text = message.getSignedContent();
            if (Shape.fromText(text) == null) return true; // normal chat
            handleThought(sender, text);
            return false; // keep it private, it's a thought
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            Swarm s = SWARMS.remove(handler.getPlayer().getUuid());
            if (s != null) s.cleanup(handler.getPlayer().getEntityWorld());
        });
    }

    private static void handleThought(ServerPlayerEntity p, String text) {
        Swarm s = SWARMS.get(p.getUuid());
        if (s == null) {
            p.sendMessage(Text.literal("ألبس الجهاز الأول: /mb give"), true);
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

    private static void give(ServerPlayerEntity p) {
        ItemStack helmet = new ItemStack(Items.NETHERITE_HELMET);
        helmet.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal(DEVICE_NAME).styled(st -> st.withItalic(false).withColor(Formatting.AQUA)));
        p.equipStack(EquipmentSlot.HEAD, helmet);

        ItemStack pen = new ItemStack(Items.BLAZE_ROD);
        pen.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal(PEN_NAME).styled(st -> st.withItalic(false).withColor(Formatting.YELLOW)));
        p.giveItemStack(pen);
    }

    private static boolean hasDevice(ServerPlayerEntity p) {
        ItemStack head = p.getEquippedStack(EquipmentSlot.HEAD);
        return head.isOf(Items.NETHERITE_HELMET) && head.getName().getString().equals(DEVICE_NAME);
    }

    private static boolean isPen(ItemStack stack) {
        return stack.isOf(Items.BLAZE_ROD) && stack.getName().getString().equals(PEN_NAME);
    }
}
