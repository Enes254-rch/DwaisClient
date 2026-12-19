package com.dwais.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.DeathScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class DwaisClient implements ClientModInitializer {
    static final MinecraftClient mc = MinecraftClient.getInstance();
    static final List<Module> modules = new ArrayList<>();
    static final int NONE = GLFW.GLFW_KEY_UNKNOWN;

    enum Category { COMBAT, MOVEMENT, RENDER, PLAYER }

    abstract static class Module {
        final String name; final Category cat; boolean enabled; final KeyBinding key;
        Module(String name, Category cat, int glfwKey) {
            this.name = name; this.cat = cat;
            this.key = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Dwais: " + name, InputUtil.Type.KEYSYM, glfwKey, "Dwais Client"));
            modules.add(this);
        }
        void toggle() {
            enabled = !enabled;
            if (enabled) onEnable(); else onDisable();
        }
        void onEnable() {}
        void onDisable() {}
        abstract void tick(ClientPlayerEntity p);
    }

    static class ClickGui extends Screen {
        static final int W = 100, H = 14;
        ClickGui() { super(Text.literal("Dwais Client")); }
        @Override public boolean shouldPause() { return false; }

        @Override
        public void render(DrawContext ctx, int mx, int my, float delta) {
            super.render(ctx, mx, my, delta);
            Category[] cats = Category.values();
            for (int i = 0; i < cats.length; i++) {
                int x = 20 + i * (W + 10), y = 20;
                ctx.fill(x, y, x + W, y + H, 0xFF6A3DE8);
                ctx.drawText(textRenderer, cats[i].name(), x + 4, y + 3, 0xFFFFFFFF, true);
                int j = 0;
                for (Module m : modules) {
                    if (m.cat != cats[i]) continue;
                    int yy = y + H + j * H;
                    ctx.fill(x, yy, x + W, yy + H, m.enabled ? 0xFF2E8B57 : 0xCC111111);
                    ctx.drawText(textRenderer, m.name, x + 4, yy + 3, 0xFFFFFFFF, true);
                    j++;
                }
            }
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            Category[] cats = Category.values();
            for (int i = 0; i < cats.length; i++) {
                int x = 20 + i * (W + 10), y = 20, j = 0;
                for (Module m : modules) {
                    if (m.cat != cats[i]) continue;
                    int yy = y + H + j * H;
                    if (button == 0 && mx >= x && mx < x + W && my >= yy && my < yy + H) { m.toggle(); return true; }
                    j++;
                }
            }
            return super.mouseClicked(mx, my, button);
        }
    }

    @Override
    public void onInitializeClient() {
        KeyBinding guiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "Dwais: ClickGUI", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, "Dwais Client"));

        // ---- COMBAT ----
        new Module("KillAura", Category.COMBAT, GLFW.GLFW_KEY_B) {
            void tick(ClientPlayerEntity p) {
                if (p.getAttackCooldownProgress(0.5f) < 1f || mc.world == null) return;
                for (Entity e : mc.world.getEntities()) {
                    if (e instanceof HostileEntity h && h.isAlive() && p.distanceTo(h) <= 4.0f) {
                        mc.interactionManager.attackEntity(p, h);
                        p.swingHand(Hand.MAIN_HAND);
                        break;
                    }
                }
            }
        };

        // ---- MOVEMENT ----
        new Module("Fly", Category.MOVEMENT, GLFW.GLFW_KEY_G) {
            void tick(ClientPlayerEntity p) {
                double y = mc.options.jumpKey.isPressed() ? 0.5 : mc.options.sneakKey.isPressed() ? -0.5 : 0;
                Vec3d v = p.getVelocity();
                p.setVelocity(v.x, y, v.z);
                p.fallDistance = 0;
            }
        };
        new Module("Speed", Category.MOVEMENT, GLFW.GLFW_KEY_H) {
            void tick(ClientPlayerEntity p) {
                float f = p.input.movementForward, s = p.input.movementSideways;
                if (f == 0 && s == 0) return;
                double yaw = Math.toRadians(p.getYaw());
                double dx = -f * Math.sin(yaw) + s * Math.cos(yaw);
                double dz = f * Math.cos(yaw) + s * Math.sin(yaw);
                double len = Math.sqrt(dx * dx + dz * dz);
                if (len == 0) return;
                p.setVelocity(dx / len * 0.4, p.getVelocity().y, dz / len * 0.4);
            }
        };
        new Module("AutoSprint", Category.MOVEMENT, GLFW.GLFW_KEY_J) {
            void tick(ClientPlayerEntity p) {
                if (p.input.movementForward > 0 && !p.horizontalCollision && !p.isSneaking()) p.setSprinting(true);
            }
        };
        new Module("Step", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                var a = p.getAttributeInstance(EntityAttributes.STEP_HEIGHT);
                if (a != null) a.setBaseValue(2.0);
            }
            void onDisable() {
                if (mc.player == null) return;
                var a = mc.player.getAttributeInstance(EntityAttributes.STEP_HEIGHT);
                if (a != null) a.setBaseValue(0.6);
            }
        };
        new Module("Spider", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                if (p.horizontalCollision && mc.options.jumpKey.isPressed()) {
                    Vec3d v = p.getVelocity();
                    p.setVelocity(v.x, 0.25, v.z);
                }
            }
        };
        new Module("Glide", Category.MOVEMENT, NONE) {
            void tick(ClientPlayerEntity p) {
                Vec3d v = p.getVelocity();
                if (!p.isOnGround() && v.y < -0.1) p.setVelocity(v.x, -0.1, v.z);
                p.fallDistance = 0;
            }
        };

        // ---- RENDER ----
        new Module("Fullbright", Category.RENDER, GLFW.GLFW_KEY_L) {
            void tick(ClientPlayerEntity p) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, 400, 0, false, false, false));
            }
            void onDisable() { if (mc.player != null) mc.player.removeStatusEffect(StatusEffects.NIGHT_VISION); }
        };

        // ---- PLAYER ----
        new Module("NoFall", Category.PLAYER, GLFW.GLFW_KEY_K) {
            void tick(ClientPlayerEntity p) {
                if (p.fallDistance > 2f && !p.isOnGround())
                    p.networkHandler.sendPacket(new PlayerMoveC2SPacket.OnGroundOnly(true, p.horizontalCollision));
            }
        };
        new Module("AutoRespawn", Category.PLAYER, NONE) {
            void tick(ClientPlayerEntity p) {}
        };

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            while (guiKey.wasPressed()) client.setScreen(new ClickGui());
            for (Module m : modules) {
                while (m.key.wasPressed()) m.toggle();
                if (m.enabled) m.tick(client.player);
            }
            if (client.currentScreen instanceof DeathScreen && modules.stream().anyMatch(m -> m.name.equals("AutoRespawn") && m.enabled))
                client.player.requestRespawn();
        });

        // ArrayList HUD (sağ üst)
        HudRenderCallback.EVENT.register((ctx, tick) -> {
            var tr = mc.textRenderer;
            ctx.drawText(tr, "Dwais Client", 4, 4, 0xFF6A3DE8, true);
            List<Module> on = new ArrayList<>();
            for (Module m : modules) if (m.enabled) on.add(m);
            on.sort(Comparator.comparingInt((Module m) -> tr.getWidth(m.name)).reversed());
            int y = 4, w = mc.getWindow().getScaledWidth();
            for (Module m : on) {
                ctx.drawText(tr, m.name, w - tr.getWidth(m.name) - 4, y, 0xFF9B7BFF, true);
                y += 10;
            }
        });
    }
}
