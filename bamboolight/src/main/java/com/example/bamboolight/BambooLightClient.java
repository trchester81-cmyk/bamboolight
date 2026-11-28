package com.example.bamboolight;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Shows a light bulb icon above bamboo that can't grow because the block
 * above its top has a light level below 9.
 *
 * The icon is drawn as a HUD overlay at the projected screen position of the
 * bamboo, which avoids the world-render APIs that changed a lot in 1.21.9+.
 */
public class BambooLightClient implements ClientModInitializer {
    private static final int RADIUS = 16;          // scan radius in blocks
    private static final int SCAN_INTERVAL = 20;   // ticks between scans
    private static final int MAX_ICONS = 48;
    private static final int MIN_LIGHT = 9;        // bamboo needs light >= 9 above it
    private static final int MAX_HEIGHT = 16;      // bamboo stops growing at 16 blocks

    private static final ItemStack ICON = new ItemStack(Items.LIGHT);
    private static final List<BlockPos> NEEDS_LIGHT = new ArrayList<>();
    private static int cooldown = 0;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(BambooLightClient::scan);
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.MISC_OVERLAYS,
                Identifier.of("bamboolight", "icons"),
                BambooLightClient::render);
    }

    // ---------------------------------------------------------------- scan

    private static void scan(MinecraftClient client) {
        ClientWorld world = client.world;
        if (world == null || client.player == null) {
            NEEDS_LIGHT.clear();
            return;
        }
        if (++cooldown < SCAN_INTERVAL) return;
        cooldown = 0;

        BlockPos center = client.player.getBlockPos();
        BlockPos.Mutable p = new BlockPos.Mutable();
        List<BlockPos> found = new ArrayList<>();

        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int y = -RADIUS; y <= RADIUS; y++) {
                for (int z = -RADIUS; z <= RADIUS; z++) {
                    p.set(center.getX() + x, center.getY() + y, center.getZ() + z);
                    BlockState state = world.getBlockState(p);
                    boolean bamboo = state.isOf(Blocks.BAMBOO);
                    if (!bamboo && !state.isOf(Blocks.BAMBOO_SAPLING)) continue;

                    BlockPos above = p.up();
                    // Only the top of a stalk can grow
                    if (!world.getBlockState(above).isAir()) continue;
                    // Bamboo grows when the block above has light >= 9
                    if (world.getLightLevel(above, 0) >= MIN_LIGHT) continue;
                    // Fully grown stalks don't need light any more
                    if (bamboo && stalkHeight(world, p) >= MAX_HEIGHT) continue;

                    found.add(p.toImmutable());
                }
            }
        }

        found.sort(Comparator.comparingDouble(pos -> pos.getSquaredDistance(center)));
        NEEDS_LIGHT.clear();
        NEEDS_LIGHT.addAll(found.size() > MAX_ICONS ? found.subList(0, MAX_ICONS) : found);
    }

    private static int stalkHeight(ClientWorld world, BlockPos top) {
        int h = 1;
        while (world.getBlockState(top.down(h)).isOf(Blocks.BAMBOO)) h++;
        return h;
    }

    // -------------------------------------------------------------- render

    private static void render(DrawContext ctx, RenderTickCounter tickCounter) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null || client.player == null || client.options.hudHidden) return;
        if (NEEDS_LIGHT.isEmpty()) return;

        var camera = client.gameRenderer.getCamera();
        Vec3d camPos = camera.getCameraPos();
        double yaw = Math.toRadians(camera.getYaw());
        double pitch = Math.toRadians(camera.getPitch());

        // Camera basis vectors (Minecraft convention: yaw 0 faces +Z)
        Vec3d forward = new Vec3d(
                -Math.sin(yaw) * Math.cos(pitch),
                -Math.sin(pitch),
                Math.cos(yaw) * Math.cos(pitch));
        Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d up = right.crossProduct(forward);

        int w = ctx.getScaledWindowWidth();
        int h = ctx.getScaledWindowHeight();
        double tanHalfFov = Math.tan(Math.toRadians(client.options.getFov().getValue()) / 2.0);
        double aspect = (double) w / h;

        for (BlockPos pos : NEEDS_LIGHT) {
            // Float the icon just above the top of the bamboo
            Vec3d target = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.6, pos.getZ() + 0.5);
            Vec3d d = target.subtract(camPos);

            double depth = d.dotProduct(forward);
            if (depth < 0.5) continue; // behind or too close

            double ndcX = d.dotProduct(right) / (depth * tanHalfFov * aspect);
            double ndcY = d.dotProduct(up) / (depth * tanHalfFov);
            if (Math.abs(ndcX) > 1.1 || Math.abs(ndcY) > 1.1) continue; // off screen

            // Hide icons that are behind walls
            var hit = client.world.raycast(new RaycastContext(
                    camPos, target,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    client.player));
            if (hit.getType() != HitResult.Type.MISS) continue;

            float screenX = (float) (w / 2.0 + ndcX * w / 2.0);
            float screenY = (float) (h / 2.0 - ndcY * h / 2.0);
            float scale = (float) MathHelper.clamp(6.0 / depth, 0.5, 1.5);

            var m = ctx.getMatrices();
            m.pushMatrix();
            m.translate(screenX, screenY);
            m.scale(scale, scale);
            ctx.drawItem(ICON, -8, -8);
            m.popMatrix();
        }
    }
}
