package com.example;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ExampleMod implements ClientModInitializer {
private enum State {
IDLE,
MOVE_TO_CHEST,
LOOTING,
WAIT_PVP,
DONE
}

private static KeyMapping toggleKey;
private static KeyMapping addChestKey;
private static KeyMapping menuKey;

private static boolean enabled;
private static boolean wasToggleDown;
private static boolean wasAddChestDown;

private static State state = State.IDLE;
private static int chestIndex;
private static int pvpTicks;
private static int lootCooldown;
private static int stuckTicks;
private static Vec3 lastPos = Vec3.ZERO;

private static final List<BlockPos> chests = new ArrayList<>();
private static BlockPos safePos;

@Override
public void onInitializeClient() {
    loadConfig();

    toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.wardenbot.toggle", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_J, KeyMapping.Category.MISC));
    addChestKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.wardenbot.add_chest", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K, KeyMapping.Category.MISC));
    menuKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.wardenbot.menu", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_U, KeyMapping.Category.MISC));

    ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
}

private void onTick(Minecraft client) {
    if (pvpTicks > 0) pvpTicks--;
    if (lootCooldown > 0) lootCooldown--;

    while (menuKey != null && menuKey.consumeClick()) {
        if (client.screen == null) {
            client.setScreen(new WardenScreen());
        }
    }

    if (client.player == null || client.level == null) {
        stopMovement(client);
        return;
    }

    if (isJustPressed(addChestKey, true)) {
        BlockPos pos = client.player.blockPosition().below();
        chests.add(pos);
        saveConfig();
        toast(client, "Добавлен сундук: " + pos.toShortString());
    }

    if (isJustPressed(toggleKey, false)) {
        enabled = !enabled;
        if (!enabled) {
            stopMovement(client);
            state = State.IDLE;
        } else {
            state = State.IDLE;
            stuckTicks = 0;
            lastPos = client.player.position();
        }
        saveConfig();
        toast(client, "WardenBot: " + (enabled ? "ON" : "OFF"));
    }

    if (!enabled || client.gameMode == null || client.screen instanceof WardenScreen) {
        stopMovement(client);
        return;
    }

    tickBot(client, client.player);
}

private static boolean isJustPressed(KeyMapping mapping, boolean isAddChest) {
    if (mapping == null) return false;
    boolean down = mapping.isDown();
    boolean prev = isAddChest ? wasAddChestDown : wasToggleDown;
[28.12.2026 00:56] Lanuir: if (isAddChest) wasAddChestDown = down;
    else wasToggleDown = down;
    while (mapping.consumeClick()) { /* drain */ }
    return down && !prev;
}

private static void tickBot(Minecraft client, Player player) {
    if (state == State.WAIT_PVP) {
        stopMovement(client);
        if (pvpTicks <= 0) {
            if (client.getConnection() != null) {
                client.getConnection().sendCommand("home 1");
            }
            state = State.DONE;
            enabled = false;
            saveConfig();
            toast(client, "PvP завершён -> /home 1");
        }
        return;
    }

    if (chests.isEmpty()) {
        stopMovement(client);
        return
