package com.wardenbot;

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
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class WardenBotMod implements ClientModInitializer {
    private enum State {
        IDLE,
        MOVE_TO_CHEST,
        OPENING_CONTAINER,
        LOOTING,
        WAIT_PVP,
        DONE
    }

    private static final Pattern TIMER_MMSS = Pattern.compile("\\b(\\d{1,2}):(\\d{2})\\b");
    private static final Pattern TIMER_SEC = Pattern.compile("\\b(\\d{1,3})\\s*(?:с|сек|s|sec)\\b", Pattern.CASE_INSENSITIVE);

    private static KeyMapping toggleKey;
    private static KeyMapping addChestKey;
    private static KeyMapping menuKey;
    private static KeyMapping scanTimerKey;

    private static boolean enabled;
    private static boolean wasToggleDown;
    private static boolean wasAddChestDown;
    private static boolean wasScanDown;

    private static State state = State.IDLE;
    private static int chestIndex;
    private static int pvpTicks;
    private static int openWaitTicks;
    private static int lootStepDelay;
    private static int closeWaitTicks;
    private static int stuckTicks;
    private static BlockPos activeChest;
    private static Vec3 lastPos = Vec3.ZERO;

    private static final List<BlockPos> chests = new ArrayList<>();
    private static final Map<BlockPos, Integer> chestCooldowns = new HashMap<>();

    @Override
    public void onInitializeClient() {
        loadConfig();

        toggleKey = KeyBindingHelper.registerKeyBinding(createKeyMapping("key.wardenbot.toggle", GLFW.GLFW_KEY_J));
        addChestKey = KeyBindingHelper.registerKeyBinding(createKeyMapping("key.wardenbot.add_chest", GLFW.GLFW_KEY_K));
        menuKey = KeyBindingHelper.registerKeyBinding(createKeyMapping("key.wardenbot.menu", GLFW.GLFW_KEY_U));
        scanTimerKey = KeyBindingHelper.registerKeyBinding(createKeyMapping("key.wardenbot.scan_timer", GLFW.GLFW_KEY_I));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private static KeyMapping createKeyMapping(String translationKey, int keyCode) {
        try {
            return new KeyMapping(translationKey, InputConstants.Type.KEYSYM, keyCode, KeyMapping.Category.MISC);
        } catch (Throwable ignored) {
            try {
                Constructor<KeyMapping> ctor = KeyMapping.class.getConstructor(
                        String.class, InputConstants.Type.class, int.class, String.class);
                return ctor.newInstance(translationKey, InputConstants.Type.KEYSYM, keyCode, "key.categories.misc");
            } catch (Throwable e) {
                throw new RuntimeException("Failed to register KeyMapping for " + translationKey, e);
            }
        }
    }

    private void onTick(Minecraft client) {
        if (pvpTicks > 0) pvpTicks--;
        if (lootStepDelay > 0) lootStepDelay--;
        if (closeWaitTicks > 0) closeWaitTicks--;
        tickChestCooldowns();

        while (menuKey != null && menuKey.consumeClick()) {
            if (client.screen == null) {
                client.setScreen(new WardenScreen());
            }
        }

        if (client.player == null || client.level == null) {
            stopMovement(client);
            return;
        }

        if (isJustPressed(addChestKey, 1)) {
            BlockPos pos = client.player.blockPosition().below();
            chests.add(pos);
            saveConfig();
            toast(client, "Добавлен сундук: " + pos.toShortString());
        }

        if (isJustPressed(scanTimerKey, 2)) {
            BlockPos anchor = chests.isEmpty() ? client.player.blockPosition() : chests.get(chestIndex % chests.size());
            debugNearbyTimers(client, anchor);
        }

        if (isJustPressed(toggleKey, 0)) {
            enabled = !enabled;
            if (!enabled) {
                stopMovement(client);
                state = State.IDLE;
                activeChest = null;
            } else {
                state = State.IDLE;
                activeChest = null;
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

    private static void tickChestCooldowns() {
        Iterator> it = chestCooldowns.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Integer> entry = it.next();
            int next = entry.getValue() - 1;
            if (next <= 0) {
                it.remove();
            } else {
                entry.setValue(next);
            }
        }
    }

    private static boolean isJustPressed(KeyMapping mapping, int id) {
        if (mapping == null) return false;
        boolean down = mapping.isDown();
        boolean prev;
        if (id == 1) {
            prev = wasAddChestDown;
            wasAddChestDown = down;
        } else if (id == 2) {
            prev = wasScanDown;
            wasScanDown = down;
        } else {
            prev = wasToggleDown;
            wasToggleDown = down;
        }
        while (mapping.consumeClick()) { /* drain */ }
        return down && !prev;
    }

    private static void tickBot(Minecraft client, Player player) {
        if (state == State.WAIT_PVP) {
            stopMovement(client);
            if (pvpTicks <= 0) {
                sendHomeCommand(client);
                state = State.DONE;
                enabled = false;
                activeChest = null;
                saveConfig();
                toast(client, "PvP завершён -> /home 1");
            }
            return;
        }

        if (chests.isEmpty()) {
            stopMovement(client);
            return;
        }

        if (!(player instanceof LocalPlayer localPlayer)) {
            return;
        }

        if (state == State.OPENING_CONTAINER) {
            stopMovement(client);
            if (isContainerOpen(localPlayer)) {
                state = State.LOOTING;
                lootStepDelay = 2;
                closeWaitTicks = 100;
                return;
            }
            openWaitTicks--;
            if (openWaitTicks <= 0) {
                if (activeChest != null) {
                    chestCooldowns.put(activeChest, 20 * 5);
                }
                activeChest = null;
                state = State.IDLE;
            }
            return;
        }

        if (state == State.LOOTING) {
            stopMovement(client);
            if (!isContainerOpen(localPlayer)) {
                finishLootAndStartPvp(client);
                return;
            }
            if (closeWaitTicks <= 0) {
                localPlayer.clientSideCloseContainer();
                finishLootAndStartPvp(client);
                return;
            }
            if (lootStepDelay > 0) {
                return;
            }
            boolean movedAny = lootNextStack(client, localPlayer);
            if (!movedAny) {
                localPlayer.clientSideCloseContainer();
                finishLootAndStartPvp(client);
            } else {
                lootStepDelay = 3;
            }
            return;
        }

        int bestIdx = pickBestChestIndex(client, player);
        if (bestIdx >= 0) {
            chestIndex = bestIdx;
        }

        BlockPos target = chests.get(chestIndex % chests.size());
        activeChest = target;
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
                    chestCooldowns.put(target, 20 * 10);
                    chestIndex = (chestIndex + 1) % chests.size();
                    stuckTicks = 0;
                }
            } else {
                stuckTicks = 0;
                lastPos = player.position();
            }
            return;
        }

        stopMovement(client);
        facePos(player, center);
        BlockHitResult hit = new BlockHitResult(center, Direction.UP, target, false);
        client.gameMode.useItemOn(localPlayer, InteractionHand.MAIN_HAND, hit);
        state = State.OPENING_CONTAINER;
        openWaitTicks = 40;
        toast(client, "Открываю сундук...");
    }

    private static void sendHomeCommand(Minecraft client) {
        var conn = client.getConnection();
        if (conn == null) return;
        try {
            Method m = conn.getClass().getMethod("sendCommand", String.class);
            m.invoke(conn, "home 1");
        } catch (Throwable ignored) {
            if (client.player != null) {
                client.player.connection.sendChat("/home 1");
            }
        }
    }

    private static void finishLootAndStartPvp(Minecraft client) {
        if (activeChest != null) {
            chestCooldowns.put(activeChest, 20 * 45);
        }
        pvpTicks = 30 * 20;
        state = State.WAIT_PVP;
        toast(client, "Сундук залутан, ждём 30с PvP");
    }

    private static boolean isContainerOpen(LocalPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        return menu != null && menu != player.inventoryMenu && menu.slots.size() > 36;
    }

    private static int pickBestChestIndex(Minecraft client, Player player) {
        if (client.level == null || chests.isEmpty()) return -1;
        int bestIdx = -1;
        int bestScore = Integer.MAX_VALUE;
        double bestDist = Double.MAX_VALUE;

        for (int i = 0; i < chests.size(); i++) {
            BlockPos pos = chests.get(i);
            int cd = chestCooldowns.getOrDefault(pos, 0);
            Integer sec = readStandTimerSeconds(client, pos);
            double dist = player.distanceToSqr(Vec3.atCenterOf(pos));

            int baseSec = (sec != null) ? sec : 999_999;
            int penalty = (cd > 0) ? 1_000_000 + cd : 0;
            int score = penalty + baseSec;

            if (score < bestScore || (score == bestScore && dist < bestDist)) {
                bestScore = score;
                bestDist = dist;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static Integer readStandTimerSeconds(Minecraft client, BlockPos pos) {
        if (client.level == null) return null;
        AABB box = new AABB(pos).inflate(2.5, 4.0, 2.5);
        Integer best = null;

        for (ArmorStand stand : client.level.getEntitiesOfClass(ArmorStand.class, box)) {
            Component custom = stand.getCustomName();
            if (custom == null) continue;
            Integer parsed = parseTimerSeconds(custom.getString());
            if (parsed != null && (best == null || parsed < best)) {
                best = parsed;
            }
        }

        for (Display.TextDisplay display : client.level.getEntitiesOfClass(Display.TextDisplay.class, box)) {
            Component text = display.getText();
            if (text == null) continue;
            Integer parsed = parseTimerSeconds(text.getString());
            if (parsed != null && (best == null || parsed < best)) {
                best = parsed;
            }
        }
        return best;
    }

    private static Integer parseTimerSeconds(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.replaceAll("§.", "").trim();
        Matcher m1 = TIMER_MMSS.matcher(clean);
        if (m1.find()) {
            int min = Integer.parseInt(m1.group(1));
            int sec = Integer.parseInt(m1.group(2));
            return min * 60 + sec;
        }
        Matcher m2 = TIMER_SEC.matcher(clean);
        if (m2.find()) {
            return Integer.parseInt(m2.group(1));
        }
        return null;
    }

    private static void debugNearbyTimers(Minecraft client, BlockPos anchor) {
        if (client.level == null || client.player == null) return;
        AABB box = new AABB(anchor).inflate(3.5, 4.5, 3.5);
        List<Entity> entities = client.level.getEntitiesOfClass(Entity.class, box,
                e -> e instanceof ArmorStand || e instanceof Display.TextDisplay || e.hasCustomName());
        if (entities.isEmpty()) {
            client.player.displayClientMessage(Component.literal("[WardenBot] Стойки/тексты рядом не найдены"), false);
            return;
        }
        for (Entity e : entities) {
            String name;
            if (e instanceof Display.TextDisplay td) {
                name = td.getText().getString();
            } else {
                name = e.getCustomName() != null ? e.getCustomName().getString() : "<no name>";
            }
            client.player.displayClientMessage(Component.literal(
                    "[WardenBot] " + e.getType().toShortString() + ": " + name), false);
        }
    }

    private static boolean lootNextStack(Minecraft client, LocalPlayer player) {
        if (client.gameMode == null || !isContainerOpen(player)) return false;
        AbstractContainerMenu menu = player.containerMenu;
        int containerSlots = Math.max(0, menu.slots.size() - 36);
        for (int i = 0; i < containerSlots; i++) {
            ItemStack stack = menu.slots.get(i).getItem();
            if (!stack.isEmpty()) {
                client.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, player);
                return true;
            }
        }
        return false;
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
                        String clean = token.replaceAll("[^0-9- ]", " ").trim();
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
        private Button addButton;

        private WardenScreen() {
            super(Component.literal("WardenBot"));
        }

        @Override
        protected void init() {
            int w = 220;
            int left = (this.width - w) / 2;
            int top = (this.height - 140) / 2;

            addRenderableWidget(Button.builder(
                    Component.literal("Статус: " + (enabled ? "ON" : "OFF")), b -> {
                        enabled = !enabled;
                        saveConfig();
                        b.setMessage(Component.literal("Статус: " + (enabled ? "ON" : "OFF")));
                    }).bounds(left, top, w, 20).build());

            addButton = addRenderableWidget(Button.builder(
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
                        chestCooldowns.clear();
                        chestIndex = 0;
                        activeChest = null;
                        saveConfig();
                        if (addButton != null) {
                            addButton.setMessage(Component.literal("+ Сундук (0)"));
                        }
                    }).bounds(left, top + 52, w, 20).build());

            addRenderableWidget(Button.builder(
                    Component.literal("Сброс состояния"), b -> {
                        state = State.IDLE;
                        pvpTicks = 0;
                        activeChest = null;
                        chestCooldowns.clear();
                    }).bounds(left, top + 78, w, 20).build());
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            g.fill(0, 0, this.width, this.height, 0x88000000);
            g.drawCenteredString(this.font,
                    String.format(Locale.ROOT, "State: %s | PvP: %ds", state.name(), pvpTicks / 20),
                    this.width / 2, this.height / 2 - 90, 0xFFFFFFFF);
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
