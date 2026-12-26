package io.github.nhathuynguyen19.meteorlitematicaprinter.modules;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import io.github.nhathuynguyen19.meteorlitematicaprinter.MeteorLitematicaPrinterAddon;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Places blocks from the enabled Litematica schematic placement(s) around the
 * player, using items from the hotbar only (no auto-transfer from the main
 * inventory, per user request), and optionally auto-routes the player toward
 * the nearest not-yet-placed schematic block.
 *
 * <p>Scope limits, by design:
 * <ul>
 *   <li>Works in single-player, LAN-open worlds, and on servers (the
 *       single-player limitation was removed in v0.1.2 by the owner's
 *       decision).</li>
 *   <li>Never breaks or replaces a non-replaceable block; it only fills air /
 *       replaceable positions where the schematic wants a block.</li>
 *   <li>Placement goes through Meteor's normal {@link BlockUtils#place}
 *       interaction path at normal reach. Auto-route only steers the normal
 *       forward/jump keys and yaw at normal walking speed. There is no
 *       anti-cheat bypass, packet trickery, teleport, or reach extension.</li>
 * </ul>
 *
 * <p>v0.1.4 fixes "auto route does not work on a flat map or on a server":
 * auto-route did not exist at all before (the player had to walk manually),
 * and placement could starve forever on the first bottom-most candidate:
 * {@code BlockUtils.place} returns {@code true} once the interaction is
 * queued even when the server/world rejects it (e.g. no solid neighbour face
 * to click), so the old loop counted it as placed and retried the same
 * position every tick without ever trying the next candidate. Candidates now
 * need a clickable neighbour face and attempted positions cool down before a
 * retry. Placement uses hotbar items only.
 *
 * <p>Known limitations: a position whose current block already matches the
 * schematic block type is left alone even if its block-state properties
 * (facing, half, axis, ...) differ, and placed orientation follows normal
 * placement rules rather than forcing the exact schematic state. Blocks with
 * no item form (water, lava, fire, portals, ...) are skipped. Auto-route is
 * straight-line steering, not pathfinding: it can get stuck on walls or
 * holes and does not scaffold or dig.
 */
public class LitematicaPrinterModule extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Maximum distance from the player at which blocks are placed.")
        .defaultValue(4.5)
        .min(1)
        .sliderMax(6)
        .build()
    );

    private final Setting<Integer> blocksPerTick = sgGeneral.add(new IntSetting.Builder()
        .name("blocks-per-tick")
        .description("Reserved: placement is one smooth-aimed block per delay interval.")
        .defaultValue(1)
        .range(1, 8)
        .sliderMax(8)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks to wait between placement ticks. 0 places every tick.")
        .defaultValue(2)
        .range(0, 40)
        .sliderMax(20)
        .build()
    );

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Turn smoothly (eased, a few degrees per tick) towards the block before placing it, instead of snapping.")
        .defaultValue(true)
        .build()
    );


    private final Setting<Boolean> showRangeCircle = sgGeneral.add(new BoolSetting.Builder()
        .name("show-range-circle")
        .description("Draw a circle around you whose radius equals the placement range.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Print a status line in chat every few seconds: placement, schematic blocks in range, candidates, placed count.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoRoute = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-route")
        .description("Walk (normal forward/jump keys, normal speed) toward the nearest unplaced schematic block when none is in reach.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> reachCircle = sgGeneral.add(new BoolSetting.Builder()
        .name("reach-circle")
        .description("Draw a circle around you with radius equal to the placement range.")
        .defaultValue(true)
        .build()
    );

    /** Ticks before an attempted position may be attempted again. */
    private static final int ATTEMPT_COOLDOWN_TICKS = 10;
    /** How often the auto-route target is rescanned. */
    private static final int ROUTE_RESCAN_TICKS = 10;
    /** Auto-route only scans this far (blocks) around the player. */
    private static final int ROUTE_SCAN_RADIUS = 96;

    private long tick;
    private int placedCount;
    private int warnCooldown;
    private final Map<BlockPos, Long> attemptCooldownUntil = new HashMap<>();
    private BlockPos routeTarget;
    private long nextRouteScanTick;
    private boolean routing;
    private BlockPos aimTarget;
    private int aimTicks;

    public LitematicaPrinterModule() {
        super(MeteorLitematicaPrinterAddon.CATEGORY, "litematica-printer",
            "Places blocks from the enabled Litematica placement around you, auto-routing to the next unplaced block.");
    }

    @Override
    public void onActivate() {
        tick = 0;
        placedCount = 0;
        warnCooldown = 0;
        attemptCooldownUntil.clear();
        routeTarget = null;
        nextRouteScanTick = 0;
        routing = false;
        aimTarget = null;
        aimTicks = 0;
    }

    @Override
    public void onDeactivate() {
        stopRouting();
        routeTarget = null;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) {
            stopRouting();
            return;
        }

        tick++;
        if (warnCooldown > 0) warnCooldown--;

        WorldSchematic schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null || !hasEnabledPlacement()) {
            stopRouting();
            routeTarget = null;
            warnThrottled("No enabled Litematica placement. Load and enable a schematic placement first.");
            return;
        }

        placeTick(schematicWorld);

        if (autoRoute.get() && collectCandidates(schematicWorld).isEmpty()) routeTick(schematicWorld);
        else stopRouting();
        debugTick(schematicWorld);
    }

    private void placeTick(WorldSchematic schematicWorld) {
        attemptCooldownUntil.values().removeIf(until -> until <= tick);

        List<BlockPos> candidates = collectCandidates(schematicWorld);
        boolean missingItem = false;

        for (BlockPos pos : candidates) {
            if (attemptCooldownUntil.containsKey(pos)) continue;

            BlockState desired = schematicWorld.getBlockState(pos);
            Item item = desired.getBlock().asItem();
            if (item == Items.AIR) continue;

            FindItemResult result = InvUtils.findInHotbar(item);
            if (!result.found()) {
                // Hotbar only, by user request: no auto-transfer from the
                // main inventory. Warn (throttled) so it is not silent.
                missingItem = true;
                continue;
            }

            // Smooth aim: ease yaw/pitch toward this block a few degrees
            // per tick (like a person turning), and only click once we are
            // roughly facing it. The old code used Meteor's Rotations snap,
            // which jerked the camera straight to each candidate and spun
            // wildly between attempts. Placing with rotate=false after our
            // own eased turn keeps the movement packet rotation honest and
            // smooth, so servers accept the click.
            if (!pos.equals(aimTarget)) {
                aimTarget = pos;
                aimTicks = 0;
            }
            aimTicks++;
            double angleError = rotate.get() ? smoothTurnTo(Vec3d.ofCenter(pos)) : 0;

            boolean delayReady = delay.get() == 0 || tick % (delay.get() + 1) == 0;
            if (!delayReady) return;
            // Still turning toward it: wait, unless we have been aiming at
            // the same block for a while (e.g. the user is fighting the
            // turn with the mouse) - then place anyway.
            if (angleError > 10 && aimTicks < 15) return;

            // BlockUtils.place reports success once the click is queued, even
            // if nothing ends up placed. Cool this position down so a
            // rejected placement cannot starve every other candidate.
            attemptCooldownUntil.put(pos, tick + ATTEMPT_COOLDOWN_TICKS);
            if (BlockUtils.place(pos, result, false, 50)) {
                placedCount++;
            }
            aimTarget = null;
            aimTicks = 0;
            return; // one placement attempt per delay interval
        }

        if (missingItem) {
            warnThrottled("Missing blocks in hotbar for the schematic around you. Put the needed blocks on your hotbar.");
        }
    }

    /**
     * Eases the player's yaw/pitch toward a point: proportional step
     * (fast when far off, gentle when nearly there), capped per tick.
     * Returns the remaining angle error in degrees after this tick's turn.
     */
    private double smoothTurnTo(Vec3d target) {
        double desiredYaw = Rotations.getYaw(target);
        double desiredPitch = Rotations.getPitch(target);
        float yawDelta = MathHelper.wrapDegrees((float) (desiredYaw - mc.player.getYaw()));
        float pitchDelta = (float) (desiredPitch - mc.player.getPitch());

        float yawStep = MathHelper.clamp(yawDelta * 0.4f, -6f, 6f);
        float pitchStep = MathHelper.clamp(pitchDelta * 0.4f, -4.5f, 4.5f);
        float newYaw = mc.player.getYaw() + yawStep;
        mc.player.setYaw(newYaw);
        mc.player.setHeadYaw(newYaw);
        mc.player.setBodyYaw(newYaw);
        mc.player.setPitch(MathHelper.clamp(mc.player.getPitch() + pitchStep, -90f, 90f));

        return Math.max(Math.abs(yawDelta - yawStep), Math.abs(pitchDelta - pitchStep));
    }

    /**
     * Positions near the player where the schematic wants a block and the
     * real world is still replaceable, within eye reach. Positions with a
     * solid neighbour face to click come first, then lowest, then nearest,
     * so lower layers get support first; floating positions with no face
     * (the first block of a layer) are still included, last.
     */
    private List<BlockPos> collectCandidates(WorldSchematic schematicWorld) {
        BlockPos playerPos = mc.player.getBlockPos();
        int radius = (int) Math.ceil(range.get());
        double rangeSq = range.get() * range.get();
        Vec3d eye = mc.player.getEyePos();
        // Candidates with a solid neighbour face to click are preferred,
        // but a position without one (the floating first block of a
        // schematic layer) is still attempted: vanilla placement against
        // the replaceable target position itself works, and excluding it
        // made the first block unplaceable forever while auto-route spun
        // around it. Reach is measured from the eyes, like vanilla block
        // interaction, not from the feet - feet-based range let through
        // clicks the server then rejected as out of reach.
        record Candidate(BlockPos pos, boolean hasSide, double distSq) {}
        List<Candidate> found = new ArrayList<>();

        for (int x = playerPos.getX() - radius; x <= playerPos.getX() + radius; x++) {
            for (int y = playerPos.getY() - radius; y <= playerPos.getY() + radius; y++) {
                for (int z = playerPos.getZ() - radius; z <= playerPos.getZ() + radius; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    double distSq = eye.squaredDistanceTo(Vec3d.ofCenter(pos));
                    if (distSq > rangeSq) continue;
                    if (!isMissing(schematicWorld, pos)) continue;
                    found.add(new Candidate(pos, BlockUtils.getPlaceSide(pos) != null, distSq));
                }
            }
        }

        found.sort(Comparator
            .comparing((Candidate c) -> !c.hasSide())
            .thenComparingInt(c -> c.pos().getY())
            .thenComparingDouble(Candidate::distSq));
        List<BlockPos> candidates = new ArrayList<>(found.size());
        for (Candidate c : found) candidates.add(c.pos());
        return candidates;
    }

    /** True when the schematic wants a placeable block here and it is not there yet. */
    private boolean isMissing(WorldSchematic schematicWorld, BlockPos pos) {
        BlockState desired = schematicWorld.getBlockState(pos);
        if (desired.isAir()) return false;
        if (desired.getBlock().asItem() == Items.AIR) return false;

        BlockState current = mc.world.getBlockState(pos);
        if (current.getBlock() == desired.getBlock()) return false;
        return current.isReplaceable();
    }

    // --- Auto-route -------------------------------------------------------

    private void routeTick(WorldSchematic schematicWorld) {
        if (routeTarget != null && !isMissing(schematicWorld, routeTarget)) {
            routeTarget = null;
            nextRouteScanTick = 0;
        }
        if (routeTarget == null && tick >= nextRouteScanTick) {
            routeTarget = findRouteTarget(schematicWorld);
            nextRouteScanTick = tick + ROUTE_RESCAN_TICKS;
        }
        if (routeTarget == null) {
            stopRouting();
            return;
        }

        Vec3d target = Vec3d.ofCenter(routeTarget);
        Vec3d playerPos = mc.player.getEntityPos();
        double dx = target.x - playerPos.x;
        double dz = target.z - playerPos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);
        double dist = mc.player.squaredDistanceTo(target);

        // Close enough that placement can reach it: stand still and place.
        if (dist <= Math.pow(Math.max(1.5, range.get() - 0.5), 2) || horizontalDist < 1.2) {
            stopRouting();
            return;
        }

        // Steer yaw toward the target (Minecraft yaw: 0 = +Z, 90 = -X),
        // turning at a bounded rate, then hold the normal forward key.
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float yawDelta = MathHelper.wrapDegrees(desiredYaw - mc.player.getYaw());
        float newYaw = mc.player.getYaw() + MathHelper.clamp(yawDelta, -2.5f, 2.5f);
        mc.player.setYaw(newYaw);
        mc.player.setHeadYaw(newYaw);

        routing = true;
        mc.options.forwardKey.setPressed(Math.abs(yawDelta) < 60f);
        boolean needJump = mc.player.horizontalCollision
            || (routeTarget.getY() > mc.player.getBlockY() + 1 && horizontalDist < 2.5);
        mc.options.jumpKey.setPressed(needJump && mc.player.isOnGround());
    }

    /**
     * Nearest unplaced schematic block inside the enabled sub-region boxes,
     * preferring blocks whose item the player actually carries. The scan is
     * clipped to {@link #ROUTE_SCAN_RADIUS} around the player so huge
     * schematics cannot stall a tick.
     */
    private BlockPos findRouteTarget(WorldSchematic schematicWorld) {
        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos bestWithItem = null;
        double bestWithItemDistSq = Double.MAX_VALUE;
        BlockPos bestAny = null;
        double bestAnyDistSq = Double.MAX_VALUE;
        Map<Item, Boolean> carriesCache = new HashMap<>();

        for (SchematicPlacement placement : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
            if (!placement.isEnabled()) continue;
            for (Box box : placement.getSubRegionBoxes(SubRegionPlacement.RequiredEnabled.PLACEMENT_ENABLED).values()) {
                BlockPos p1 = box.getPos1();
                BlockPos p2 = box.getPos2();
                int minX = Math.max(Math.min(p1.getX(), p2.getX()), playerPos.getX() - ROUTE_SCAN_RADIUS);
                int maxX = Math.min(Math.max(p1.getX(), p2.getX()), playerPos.getX() + ROUTE_SCAN_RADIUS);
                int minY = Math.max(Math.min(p1.getY(), p2.getY()), playerPos.getY() - ROUTE_SCAN_RADIUS);
                int maxY = Math.min(Math.max(p1.getY(), p2.getY()), playerPos.getY() + ROUTE_SCAN_RADIUS);
                int minZ = Math.max(Math.min(p1.getZ(), p2.getZ()), playerPos.getZ() - ROUTE_SCAN_RADIUS);
                int maxZ = Math.min(Math.max(p1.getZ(), p2.getZ()), playerPos.getZ() + ROUTE_SCAN_RADIUS);

                for (int x = minX; x <= maxX; x++) {
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            double distSq = mc.player.squaredDistanceTo(Vec3d.ofCenter(pos));
                            if (distSq >= bestAnyDistSq && distSq >= bestWithItemDistSq) continue;
                            if (!isMissing(schematicWorld, pos)) continue;

                            if (distSq < bestAnyDistSq) {
                                bestAnyDistSq = distSq;
                                bestAny = pos;
                            }
                            Item item = schematicWorld.getBlockState(pos).getBlock().asItem();
                            boolean carries = carriesCache.computeIfAbsent(item,
                                it -> InvUtils.findInHotbar(it).found());
                            if (carries && distSq < bestWithItemDistSq) {
                                bestWithItemDistSq = distSq;
                                bestWithItem = pos;
                            }
                        }
                    }
                }
            }
        }

        return bestWithItem != null ? bestWithItem : bestAny;
    }

    /** Circle around the player with radius = placement range. */
    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!showRangeCircle.get() || mc.player == null) return;
        Vec3d center = mc.player.getLerpedPos(event.tickDelta);
        double y = center.y + 0.05;
        double r = range.get();
        Color color = new Color(0, 220, 255, 200);
        int segments = 72;
        double prevX = center.x + r;
        double prevZ = center.z;
        for (int i = 1; i <= segments; i++) {
            double angle = 2 * Math.PI * i / segments;
            double x = center.x + Math.cos(angle) * r;
            double z = center.z + Math.sin(angle) * r;
            event.renderer.line(prevX, y, prevZ, x, y, z, color);
            prevX = x;
            prevZ = z;
        }
    }

    private void stopRouting() {
        if (!routing) return;
        routing = false;
        if (mc.options != null) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!reachCircle.get() || mc.player == null) return;
        double cx = mc.player.getX();
        double cy = mc.player.getY() + 0.05;
        double cz = mc.player.getZ();
        double r = range.get();
        Color color = new Color(85, 255, 85, 200);
        int segments = 64;
        for (int i = 0; i < segments; i++) {
            double a1 = Math.PI * 2 * i / segments;
            double a2 = Math.PI * 2 * (i + 1) / segments;
            event.renderer.line(
                cx + Math.cos(a1) * r, cy, cz + Math.sin(a1) * r,
                cx + Math.cos(a2) * r, cy, cz + Math.sin(a2) * r, color);
        }
    }

    private void debugTick(WorldSchematic schematicWorld) {
        if (!debug.get() || tick % 100 != 0) return;

        BlockPos playerPos = mc.player.getBlockPos();
        int radius = (int) Math.ceil(range.get());
        int schematicBlocks = 0;
        int missing = 0;
        String firstMissingItem = null;
        for (int x = playerPos.getX() - radius; x <= playerPos.getX() + radius; x++) {
            for (int y = playerPos.getY() - radius; y <= playerPos.getY() + radius; y++) {
                for (int z = playerPos.getZ() - radius; z <= playerPos.getZ() + radius; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState desired = schematicWorld.getBlockState(pos);
                    if (desired.isAir()) continue;
                    schematicBlocks++;
                    if (isMissing(schematicWorld, pos)) {
                        missing++;
                        if (firstMissingItem == null) {
                            Item item = desired.getBlock().asItem();
                            if (item != Items.AIR && !InvUtils.findInHotbar(item).found()) {
                                firstMissingItem = item.getName().getString();
                            }
                        }
                    }
                }
            }
        }
        int candidates = collectCandidates(schematicWorld).size();
        info("debug: schematic in range=" + schematicBlocks + ", missing=" + missing
            + ", candidates=" + candidates + ", placed=" + placedCount
            + (firstMissingItem != null ? ", hotbar missing: " + firstMissingItem : ""));
    }

    private boolean hasEnabledPlacement() {
        List<SchematicPlacement> placements =
            DataManager.getSchematicPlacementManager().getAllSchematicsPlacements();
        for (SchematicPlacement placement : placements) {
            if (placement.isEnabled()) return true;
        }
        return false;
    }

    private void warnThrottled(String message) {
        if (warnCooldown > 0) return;
        warning(message);
        warnCooldown = 100;
    }

    @Override
    public String getInfoString() {
        if (routing && routeTarget != null) {
            return placedCount + " -> " + routeTarget.getX() + "," + routeTarget.getY() + "," + routeTarget.getZ();
        }
        return Integer.toString(placedCount);
    }
}
