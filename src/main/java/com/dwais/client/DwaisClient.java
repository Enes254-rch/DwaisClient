package com.dwais.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.block.entity.BedBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.DeathScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.WorldChunk;
import org.lwjgl.glfw.GLFW;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class DwaisClient implements ClientModInitializer {
    static final MinecraftClient mc = MinecraftClient.getInstance();
    static final List<Module> modules = new ArrayList<>();
    static final int NONE = GLFW.GLFW_KEY_UNKNOWN;
    static final KeyBinding.Category KEY_CATEGORY = KeyBinding.Category.create(Identifier.of("dwaisclient", "main"));

    enum Category { COMBAT, MOVEMENT, RENDER, PLAYER, WORLD }

    record Hit(int x, int z, int score) {}
    static final List<Hit> results = new ArrayList<>();
    static final Set<Long> reported = new HashSet<>();
    static final Set<Long> spawnersReported = new HashSet<>();
    static Module baseFinder, autoTotem;

    static int rainbow(int offset) {
        float h = ((System.currentTimeMillis() / 25 + offset) % 360) / 360f;
        return Color.HSBtoRGB(h, 0.55f, 1f) | 0xFF000000;
    }

    static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((int) v) : String.format("%.1f", v);
    }

    static float axisF() { return (mc.options.forwardKey.isPressed() ? 1 : 0) - (mc.options.backKey.isPressed() ? 1 : 0); }
    static float axisS() { return (mc.options.leftKey.isPressed() ? 1 : 0) - (mc.options.rightKey.isPressed() ? 1 : 0); }

    static int totems(ClientPlayerEntity p) {
        int n = p.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) ? p.getOffHandStack().getCount() : 0;
        var slots = p.playerScreenHandler.slots;
        for (int i = 9; i <= 44; i++) {
            var st = slots.get(i).getStack();
            if (st.isOf(Items.TOTEM_OF_UNDYING)) n += st.getCount();
        }
        return n;
    }

    /** Bakış yönüne göre yatay hareket. Tuşa basılıyorsa true döner. */
    static boolean moveHoriz(ClientPlayerEntity p, double speed) {
        float f = axisF(), s = axisS();
        if (f == 0 && s == 0) return false;
        double yaw = Math.toRadians(p.getYaw());
        double dx = -f * Math.sin(yaw) + s * Math.cos(yaw);
        double dz = f * Math.cos(yaw) + s * Math.sin(yaw);
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len == 0) return false;
        p.setVelocity(dx / len * speed, p.getVelocity().y, dz / len * speed);
        return true;
    }

    abstract static class Module {
        final String name, desc; final Category cat; boolean enabled; final KeyBinding key;
        boolean hasSetting; String label = ""; double val, min, max, step;

        Module(String name, String desc, Category cat, int glfwKey) {
            this.name = name; this.desc = desc; this.cat = cat;
            this.key = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Dwais: " + name, InputUtil.Type.KEYSYM, glfwKey, KEY_CATEGORY));
            modules.add(this);
        }
        Module setting(String label, double def, double min, double max, double step) {
            this.hasSetting = true; this.label = label;
            this.val = def; this.min = min; this.max = max; this.step = step;
            return this;
        }
        void cycle() {
            if (!hasSetting) return;
            val = Math.round((val + step) * 100.0) / 100.0;
            if (val > max + 1e-9) val = min;
        }
        void toggle() {
            enabled = !enabled;
            if (enabled) onEnable(); else onDisable();
            if (mc.player != null)
                mc.player.sendMessage(Text.literal("§d[Dwais] §f" + name + (enabled ? " §aAÇIK" : " §cKAPALI")), true);
        }
        void onEnable() {}
        void onDisable() {}
        abstract void tick(ClientPlayerEntity p);
    }

    // ===================== ClickGUI =====================
    static class ClickGui extends Screen {
        static final int W = 112, H = 16, GAP = 8, TOP = 26;
        boolean init, prevL, prevR;
        ClickGui() { super(Text.literal("Dwais Client")); }
        @Override public boolean shouldPause() { return false; }

        int panelX(int i) {
            int total = Category.values().length * (W + GAP) - GAP;
            return (width - total) / 2 + i * (W + GAP);
        }

        void centered(DrawContext ctx, String text, int cx, int y, int color) {
            ctx.drawText(textRenderer, text, cx - textRenderer.getWidth(text) / 2, y, color, true);
        }

        void click(double mx, double my, int button) {
            Category[] cats = Category.values();
            for (int i = 0; i < cats.length; i++) {
                int x = panelX(i), j = 0;
                for (Module m : modules) {
                    if (m.cat != cats[i]) continue;
                    int yy = TOP + H + j * H;
                    if (mx >= x && mx < x + W && my >= yy && my < yy + H) {
                        if (button == 0) m.toggle(); else m.cycle();
                        return;
                    }
                    j++;
                }
            }
        }

        @Override
        public void render(DrawContext ctx, int mx, int my, float delta) {
            super.render(ctx, mx, my, delta);

            // Tıklamaları doğrudan GLFW'den oku (sürümler arası imza değişikliklerinden bağımsız)
            long win = GLFW.glfwGetCurrentContext();
            boolean l = GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            boolean r = GLFW.glfwGetMouseButton(win, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
            if (!init) { prevL = l; prevR = r; init = true; }
            if (l && !prevL) click(mx, my, 0);
            if (r && !prevR) click(mx, my, 1);
            prevL = l; prevR = r;

            centered(ctx, "§lDwais Client", width / 2, 6, rainbow(0));
            centered(ctx, "§7Sol tık: aç/kapat   Sağ tık: ayarı değiştir", width / 2, 16, 0xFFAAAAAA);
            String tip = null;
            Category[] cats = Category.values();
            for (int i = 0; i < cats.length; i++) {
                int x = panelX(i), y = TOP;
                int accent = rainbow(i * 50);
                ctx.fillGradient(x, y, x + W, y + H, accent, 0xFF22222E);
                centered(ctx, cats[i].name(), x + W / 2, y + 4, 0xFFFFFFFF);
                int j = 0;
                for (Module m : modules) {
                    if (m.cat != cats[i]) continue;
                    int yy = y + H + j * H;
                    boolean hover = mx >= x && mx < x + W && my >= yy && my < yy + H;
                    int bg = m.enabled ? (hover ? 0xE02F2F4F : 0xE0262640) : (hover ? 0xE0262633 : 0xD015151F);
                    ctx.fill(x, yy, x + W, yy + H, bg);
                    if (m.enabled) ctx.fill(x, yy, x + 2, yy + H, accent);
                    ctx.drawText(textRenderer, m.name, x + 6, yy + 4, m.enabled ? 0xFFFFFFFF : 0xFFB0B0B0, true);
                    if (m.hasSetting) {
                        String v = fmt(m.val);
                        ctx.drawText(textRenderer, v, x + W - 5 - textRenderer.getWidth(v), yy + 4, 0xFF9B7BFF, true);
                    }
                    if (hover) tip = m.desc + (m.hasSetting ? "  [" + m.label + "]" : "");
                    j++;
                }
                ctx.fill(x, y + H + j * H, x + W, y + H + j * H + 2, accent);
            }
            if (tip != null) centered(ctx, tip, width / 2, height - 16, 0xFFFFFFFF);
        }
    }

    // ===================== Modüller =====================
    @Override
    public void onInitializeClient() {
        KeyBinding guiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "Dwais: ClickGUI", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, KEY_CATEGORY));

        // ---- COMBAT ----
        new Module("KillAura", "Yakındaki düşman mobları otomatik vurur", Category.COMBAT, GLFW.GLFW_KEY_B) {
            void tick(ClientPlayerEntity p) {
                if (p.getAttackCooldownProgress(0.5f) < 1f || mc.world == null) return;
                for (Entity e : mc.world.getEntities()) {
                    if (e instanceof HostileEntity h && h.isAlive() && p.distanceTo(h) <= val) {
                        mc.interactionManager.attackEntity(p, h);
                        p.swingHand(Hand.MAIN_HAND);
                        break;
                    }
                }
            }
        }.setting("Menzil", 4.0, 3.0, 6.0, 0.5);

        // ---- MOVEMENT ----
        new Module("Fly", "Uç: Space yüksel, Shift alçal", Category.MOVEMENT, GLFW.GLFW_KEY_G) {
            void tick(ClientPlayerEntity p) {
                double y = mc.options.jumpKey.isPressed() ? val : mc.options.sneakKey.isPressed() ? -val : 0;
                if (!moveHoriz(p, val * 0.8)) p.setVelocity(0, p.getVelocity().y, 0);
                Vec3d v = p.getVelocity();
                p.setVelocity(v.x, y, v.z);
            }
        }.setting("Hız", 0.6, 0.2, 2.0, 0.2);

        new Module("Speed", "Yürürken hızlanırsın", Category.MOVEMENT, GLFW.GLFW_KEY_H) {
            void tick(ClientPlayerEntity p) { moveHoriz(p, val); }
        }.setting("Hız", 0.4, 0.2, 1.0, 0.1);

        new Module("AutoSprint", "Otomatik koşar", Category.MOVEMENT, GLFW.GLFW_KEY_J) {
            void tick(ClientPlayerEntity p) {
                if (axisF() > 0 && !p.horizontalCollision && !p.isSneaking()) p.setSprinting(true);
            }
        };

        new Module("Step", "Yüksek bloklara zıplamadan çıkarsın", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                var a = p.getAttributeInstance(EntityAttributes.STEP_HEIGHT);
                if (a != null) a.setBaseValue(val);
            }
            void onDisable() {
                if (mc.player == null) return;
                var a = mc.player.getAttributeInstance(EntityAttributes.STEP_HEIGHT);
                if (a != null) a.setBaseValue(0.6);
            }
        }.setting("Yükseklik", 2.0, 1.0, 3.0, 0.5);

        new Module("Spider", "Duvara tırmanırsın (Space basılı)", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                if (p.horizontalCollision && mc.options.jumpKey.isPressed()) {
                    Vec3d v = p.getVelocity();
                    p.setVelocity(v.x, 0.25, v.z);
                }
            }
        };

        new Module("Glide", "Yavaş süzülerek düşersin", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                Vec3d v = p.getVelocity();
                if (!p.isOnGround() && v.y < -0.1) p.setVelocity(v.x, -0.1, v.z);
            }
        };

        new Module("Jesus", "Suyun üstünde yüzersin", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                if (p.isTouchingWater() && !p.isSneaking()) {
                    Vec3d v = p.getVelocity();
                    p.setVelocity(v.x, Math.max(v.y, 0.1), v.z);
                }
            }
        };

        new Module("AutoWalk", "Sürekli ileri yürür", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) { mc.options.forwardKey.setPressed(true); }
            void onDisable() { mc.options.forwardKey.setPressed(false); }
        };

        // ---- RENDER ----
        new Module("Fullbright", "Karanlıkta bile tam görüş", Category.RENDER, GLFW.GLFW_KEY_L) {
            void tick(ClientPlayerEntity p) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 400, 0, false, false, false));
            }
            void onDisable() { if (mc.player != null) mc.player.removeStatusEffect(StatusEffects.NIGHT_VISION); }
        };

        new Module("ESP", "Canlıları duvar arkasından parlatır", Category.RENDER, NONE) {
            void tick(ClientPlayerEntity p) {
                if (mc.world == null) return;
                for (Entity e : mc.world.getEntities())
                    if (e instanceof LivingEntity && e != p) e.setGlowing(true);
            }
            void onDisable() {
                if (mc.world == null) return;
                for (Entity e : mc.world.getEntities()) e.setGlowing(false);
            }
        };

        new Module("FovChanger", "Görüş açısını değiştirir", Category.RENDER, NONE) {
            int orig = -1;
            void onEnable() { orig = mc.options.getFov().getValue(); }
            void tick(ClientPlayerEntity p) { mc.options.getFov().setValue((int) val); }
            void onDisable() { if (orig > 0) mc.options.getFov().setValue(orig); }
        }.setting("FOV", 90, 40, 110, 10);

        // ---- PLAYER ----
        new Module("NoFall", "Düşme hasarını engeller", Category.PLAYER, GLFW.GLFW_KEY_K) {
            void tick(ClientPlayerEntity p) {
                if (!p.isOnGround() && p.getVelocity().y < -0.55)
                    p.networkHandler.sendPacket(new PlayerMoveC2SPacket.OnGroundOnly(true, p.horizontalCollision));
            }
        };

        new Module("AutoRespawn", "Ölünce otomatik doğar", Category.PLAYER, NONE) {
            void tick(ClientPlayerEntity p) {}
        };

        new Module("AntiAFK", "AFK atılmayı önler (bakışı döndürür)", Category.PLAYER, NONE) {
            int t = 0; boolean flip;
            void tick(ClientPlayerEntity p) {
                if (++t >= 100) {
                    t = 0; flip = !flip;
                    p.setYaw(p.getYaw() + (flip ? 8 : -8));
                    p.swingHand(Hand.MAIN_HAND);
                }
            }
        };

        autoTotem = new Module("AutoTotem", "Offhand'e otomatik totem koyar", Category.PLAYER, GLFW.GLFW_KEY_V) {
            int t = 0;
            void tick(ClientPlayerEntity p) {
                if (t > 0) { t--; return; }
                if (mc.interactionManager == null || p.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)) return;
                var slots = p.playerScreenHandler.slots;
                for (int i = 9; i <= 44; i++) {
                    if (slots.get(i).getStack().isOf(Items.TOTEM_OF_UNDYING)) {
                        mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, i, 40, SlotActionType.SWAP, p);
                        t = (int) val;
                        return;
                    }
                }
            }
        }.setting("Gecikme", 2, 0, 5, 1);

        // ---- WORLD ----
        baseFinder = new Module("BaseFinder", "Depolama bloklarından olası baseleri bulur", Category.WORLD, GLFW.GLFW_KEY_N) {
            int timer = 0;
            void onEnable() { reported.clear(); spawnersReported.clear(); results.clear(); timer = 0; }
            void onDisable() { results.clear(); }
            void tick(ClientPlayerEntity p) {
                if (timer-- > 0 || mc.world == null) return;
                timer = 40;
                int r = mc.options.getViewDistance().getValue();
                int pcx = p.getBlockX() >> 4, pcz = p.getBlockZ() >> 4;
                List<Hit> found = new ArrayList<>();
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        int cx = pcx + dx, cz = pcz + dz;
                        WorldChunk c = mc.world.getChunkManager().getWorldChunk(cx, cz);
                        if (c == null) continue;
                        int score = 0;
                        for (BlockEntity be : c.getBlockEntities().values()) {
                            if (be instanceof MobSpawnerBlockEntity) {
                                if (spawnersReported.add(be.getPos().asLong()))
                                    p.sendMessage(Text.literal("§d[Dwais] §eSpawner: X " + be.getPos().getX()
                                        + " Y " + be.getPos().getY() + " Z " + be.getPos().getZ()), false);
                            } else if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity
                                || be instanceof ShulkerBoxBlockEntity || be instanceof EnderChestBlockEntity
                                || be instanceof AbstractFurnaceBlockEntity || be instanceof HopperBlockEntity
                                || be instanceof BedBlockEntity || be instanceof BeaconBlockEntity) score++;
                        }
                        if (score >= val) {
                            Hit h = new Hit(cx * 16 + 8, cz * 16 + 8, score);
                            found.add(h);
                            long key = ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
                            if (reported.add(key))
                                p.sendMessage(Text.literal("§d[Dwais] §fOlası base: X " + h.x() + " Z " + h.z()
                                    + " §7(" + score + " blok)"), false);
                        }
                    }
                }
                found.sort((a, b) -> Integer.compare(b.score(), a.score()));
                results.clear();
                results.addAll(found);
            }
        }.setting("Min blok", 4, 2, 10, 1);

        // ---- Tick ----
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            while (guiKey.wasPressed()) client.setScreen(new ClickGui());
            for (Module m : modules) {
                while (m.key.wasPressed()) m.toggle();
                if (m.enabled) m.tick(client.player);
            }
            if (client.currentScreen instanceof DeathScreen
                && modules.stream().anyMatch(m -> m.name.equals("AutoRespawn") && m.enabled))
                client.player.requestRespawn();
        });

        // ---- HUD ----
        HudRenderCallback.EVENT.register((ctx, tick) -> {
            if (mc.player == null || mc.options.hudHidden) return;
            var tr = mc.textRenderer;

            String wm = "Dwais Client  §7" + mc.getCurrentFps() + " FPS  " + (int) mc.player.getX() + " "
                + (int) mc.player.getY() + " " + (int) mc.player.getZ();
            int ww = tr.getWidth(wm) + 10;
            ctx.fill(2, 2, 2 + ww, 15, 0xAA101018);
            ctx.fill(2, 2, 2 + ww, 4, rainbow(0));
            ctx.drawText(tr, wm, 7, 6, 0xFFFFFFFF, true);

            List<Module> on = new ArrayList<>();
            for (Module m : modules) if (m.enabled) on.add(m);
            on.sort(Comparator.comparingInt((Module m) -> tr.getWidth(m.name)).reversed());
            int sw = mc.getWindow().getScaledWidth(), y = 2, i = 0;
            for (Module m : on) {
                int w = tr.getWidth(m.name) + 8;
                ctx.fill(sw - w - 3, y, sw - 3, y + 11, 0x99101018);
                ctx.fill(sw - 3, y, sw - 1, y + 11, rainbow(i * 25));
                ctx.drawText(tr, m.name, sw - w + 1, y + 2, rainbow(i * 25), true);
                y += 11; i++;
            }

            int hy = 19;
            if (autoTotem != null && autoTotem.enabled) {
                ctx.fill(2, hy, 100, hy + 12, 0xAA101018);
                ctx.drawText(tr, "Totem: " + totems(mc.player), 6, hy + 2, 0xFFFFD166, true);
                hy += 14;
            }
            if (baseFinder != null && baseFinder.enabled) {
                ctx.fill(2, hy, 150, hy + 12, 0xAA101018);
                ctx.drawText(tr, "BaseFinder", 6, hy + 2, 0xFFFFD166, true);
                hy += 12;
                if (results.isEmpty()) {
                    ctx.fill(2, hy, 150, hy + 11, 0x88101018);
                    ctx.drawText(tr, "Henüz bulunamadı", 6, hy + 2, 0xFFAAAAAA, true);
                }
                int n = 0;
                for (Hit h : results) {
                    if (n++ >= 5) break;
                    int dist = (int) Math.sqrt(Math.pow(h.x() - mc.player.getX(), 2) + Math.pow(h.z() - mc.player.getZ(), 2));
                    ctx.fill(2, hy, 150, hy + 11, 0x88101018);
                    ctx.drawText(tr, "X " + h.x() + " Z " + h.z() + " (" + h.score() + ") " + dist + "m", 6, hy + 2, 0xFFFFFFFF, true);
                    hy += 11;
                }
            }
        });
    }
}
