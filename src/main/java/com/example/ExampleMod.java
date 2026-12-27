[28.12.2026 01:17] Lanuir: package com.example;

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
    if (isAddChest) wasAddChestDown = down;
[28.12.2026 01:17] Lanuir: else wasToggleDown = down;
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
        return;
    }

    BlockPos target = chests.get(chestIndex % chests.size());
    Vec3 center = Vec3.atCenterOf(target);
    double distSq = player.distanceToSqr(center);

    if (distSq > 3.2 * 3.2) {
        state = State.MOVE_TO_CHEST;
        facePos(player, center);
        setForward(client, true);

        if (player.position().distanceToSqr(lastPos) < 0.04) {
            stuckTicks++;
            if (stuckTicks > 8 && player.onGround()) {
                player.jumpFromGround();
            }
            if (stuckTicks > 50) {
                chestIndex++;
                stuckTicks = 0;
            }
        } else {
            stuckTicks = 0;
            lastPos = player.position();
        }
        return;
    }

    stopMovement(client);
    state = State.LOOTING;

    if (lootCooldown <= 0 && player instanceof LocalPlayer localPlayer) {
        BlockHitResult hit = new BlockHitResult(center, Direction.UP, target, false);
        client.gameMode.useItemOn(localPlayer, InteractionHand.MAIN_HAND, hit);
        lootQuick(client, localPlayer);
        pvpTicks = 30 * 20;
        lootCooldown = 25;
        chestIndex++;
        state = State.WAIT_PVP;
        toast(client, "Сундук открыт, ждём 30с PvP");
    }
}

private static void lootQuick(Minecraft client, LocalPlayer player) {
    if (client.gameMode == null) return;
    AbstractContainerMenu menu = player.containerMenu;
    if (menu == null || menu == player.inventoryMenu) return;

    int containerSlots = Math.max(0, menu.slots.size() - 36);
    for (int i = 0; i < containerSlots; i++) {
        ItemStack stack = menu.slots.get(i).getItem();
        if (!stack.isEmpty()) {
            client.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, player);
            break;
        }
    }
}

private static void facePos(Player player, Vec3 pos) {
    Vec3 eye = player.getEyePosition(1.0F);
    double dx = pos.x - eye.x;
    double dy = pos.y - eye.y;
    double dz = pos.z - eye.z;
    double horiz = Math.sqrt(dx * dx + dz * dz);
    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    float pitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(dy, Math.max(horiz, 1.0e-4)))), -80.0F, 80.0F);
    player.setYRot(yaw);
    player.setXRot(pitch);
}

private static void setForward(Minecraft client, boolean down) {
    if (client.options != null && client.options.keyUp != null) {
        client.options.keyUp.setDown(down);
    }
}

private static void stopMovement(Minecraft client) {
    setForward(client, false);
}

private static void toast(Minecraft client, String msg) {
    if (client.player != null) {
        client.player.displayClientMessage(Component.literal("[WardenBot] " + msg), true);
    }
}

private static Path configPath() {
    return FabricLoader.getInstance().getConfigDir().resolve("wardenbot.json");
}

private static void loadConfig() {
    try {
        Path path = configPath();
        if (!Files.exists(path)) return;
        String raw = Files.readString(path, StandardCharsets.UTF_8);
        enabled = raw.contains("\"enabled\": true");
        chests.clear();
        int idx = raw.indexOf("\"chests\": [");
        if (idx >= 0) {
            int start = idx + "\"chests\": [".length();
            int end = raw.indexOf(']', start);
            if (end > start) {
                for (String token : raw.substring(start, end).split(",")) {
                    String clean = token.
[28.12.2026 01:17] Lanuir: replaceAll("[^0-9- ]", " ").trim();
                    if (clean.isEmpty()) continue;
                    String[] xyz = clean.split("\\s+");
                    if (xyz.length == 3) {
                        chests.add(new BlockPos(
                                Integer.parseInt(xyz[0]),
                                Integer.parseInt(xyz[1]),
                                Integer.parseInt(xyz[2])));
                    }
                }
            }
        }
    } catch (Exception ignored) {
    }
}

private static void saveConfig() {
    try {
        Path path = configPath();
        Files.createDirectories(path.getParent());
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"enabled\": ").append(enabled).append(",\n  \"chests\": [");
        for (int i = 0; i < chests.size(); i++) {
            BlockPos p = chests.get(i);
            if (i > 0) sb.append(", ");
            sb.append("\"").append(p.getX()).append(" ").append(p.getY()).append(" ").append(p.getZ()).append("\"");
        }
        sb.append("]\n}\n");
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    } catch (Exception ignored) {
    }
}

private static final class WardenScreen extends Screen {
    private WardenScreen() {
        super(Component.literal("WardenBot"));
    }

    @Override
    protected void init() {
        int w = 220;
        int left = (this.width - w) / 2;
        int top = (this.height - 130) / 2;

        addRenderableWidget(Button.builder(
                Component.literal("Статус: " + (enabled ? "ON" : "OFF")), b -> {
                    enabled = !enabled;
                    saveConfig();
                    b.setMessage(Component.literal("Статус: " + (enabled ? "ON" : "OFF")));
                }).bounds(left, top, w, 20).build());

        addRenderableWidget(Button.builder(
                Component.literal("+ Сундук (" + chests.size() + ")"), b -> {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.player != null) {
                        chests.add(mc.player.blockPosition().below());
                        saveConfig();
                        b.setMessage(Component.literal("+ Сундук (" + chests.size() + ")"));
                    }
                }).bounds(left, top + 26, w, 20).build());

        addRenderableWidget(Button.builder(
                Component.literal("Очистить точки"), b -> {
                    chests.clear();
                    chestIndex = 0;
                    saveConfig();
                }).bounds(left, top + 52, w, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0x88000000);
        g.drawCenteredString(this.font,
                String.format(Locale.ROOT, "State: %s | PvP: %ds", state.name(), pvpTicks / 20),
                this.width / 2, this.height / 2 - 82, 0xFFFFFFFF);
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE || event.key() == GLFW.GLFW_KEY_U) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }
}
}
