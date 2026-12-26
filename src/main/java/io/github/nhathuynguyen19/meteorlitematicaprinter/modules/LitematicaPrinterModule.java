package io.github.nhathuynguyen19.meteorlitematicaprinter.modules;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import org.lwjgl.glfw.GLFW;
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
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.Direction;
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

    // v0.2.26 (user request 26/12 20:22): the build key is CUSTOMIZABLE,
    // not fixed to B. B is only the default. This setting is first in
    // the list so it is easy to find: click the key box, then press any
    // key (or mouse button, or key combo) to rebind start/stop building.
    // Button 1 = the module keybind (also rebindable in the Meteor GUI,
    // top of this module screen): shows all features/preview only.
    // Button 2 = this key: starts/stops actual building.
    // v0.2.27: do NOT rely on KeybindSetting's action event to toggle
    // building. On 26/12 20:31 the user's photo of 0.2.26 showed the HUD
    // still in "PREVIEW only (press B to build)" with 35/35 remaining and
    // a valid next target - building never started. The key is now polled
    // directly every tick (edge-detected in onTick), which cannot be
    // swallowed by another keybind handler or a missed release event.
    private final Setting<Keybind> startBuildingKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("start-building-key")
        .description("CUSTOMIZABLE build key - NOT fixed to B. Click this box then press any key/mouse button you want. Phim bat/dung xay: bam vao o nay roi bam phim muon dung, khong co dinh phim B.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_B))
        .build()
    );

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Maximum distance from the player at which blocks are placed.")
        .defaultValue(4.5)
        .min(1)
        .sliderMax(6)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks to wait between placements. Minimum 4 is enforced so servers do not kick for packet rate.")
        .defaultValue(10)
        .range(0, 40)
        .sliderMax(20)
        .build()
    );


    // v0.2.24 (user request 26/12 20:08): no holding Shift any more -
    // press the module keybind to turn it on and it places; press again
    // to stop. Renamed from "require-sneak" so an old saved true value
    // does not keep the Shift gate alive after updating.
    private final Setting<Boolean> requireSneak = sgGeneral.add(new BoolSetting.Builder()
        .name("hold-shift-to-place")
        .description("Only place blocks while holding Shift (sneak). Off (default): just press the module keybind to start/stop placing.")
        .defaultValue(false)
        .build()
    );

    // v0.2.25: head stays completely still like the reference video -
    // no rotation packet is sent when placing. Turn off only if a
    // server rejects placements without looking at the block.
    private final Setting<Boolean> keepHeadStill = sgGeneral.add(new BoolSetting.Builder()
        .name("keep-head-still-v2")
        .description("Place blocks without moving/rotating your head. Off by default for server placement.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Print a status line in chat every few seconds: placement, schematic blocks in range, candidates, placed count.")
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
    private static final int ATTEMPT_COOLDOWN_TICKS = 20;
    /** How often the auto-route target is rescanned. */
    private static final int ROUTE_RESCAN_TICKS = 10;
    /** Auto-route only scans this far (blocks) around the player. */
    private static final int ROUTE_SCAN_RADIUS = 96;

    private long tick;
    private int placedCount;
    private int hudTotal;
    private int hudMissing;
    private String hudCurrentBlock = "-";
    /** The exact next block that will be placed. */
    private BlockPos nextTarget;
    /** Missing blocks in range, highlighted purple like the reference video. */
    private List<BlockPos> highlightBlocks = List.of();
    private long lastPlaceTick = -1000;
    private int hudWrong;
    private int warnCooldown;
    private final Map<BlockPos, Long> attemptCooldownUntil = new HashMap<>();
    private BlockPos routeTarget;
    private long nextRouteScanTick;
    private boolean routing;
    /** False = preview only (button 1); true = building (button 2). */
    private boolean building;
    /** Previous tick's build-key state, for press edge detection. */
    private boolean buildKeyWasPressed;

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
        building = false;
        // If the build key is already held (e.g. same key as the module
        // keybind), that press must not immediately start building.
        buildKeyWasPressed = startBuildingKey.get().isPressed();
        nextTarget = null;
        highlightBlocks = List.of();
        lastPlaceTick = -1000;
        info("Preview ON - features shown, not building yet. Press " + startBuildingKey.get()
            + " to start building. Both keys are customizable (not fixed): preview key = module keybind at the top of the module screen, build key = start-building-key, first setting - click it and press any key you want.");
    }

    @Override
    public void onDeactivate() {
        building = false;
        buildKeyWasPressed = false;
        stopRouting();
        routeTarget = null;
        nextTarget = null;
        highlightBlocks = List.of();
    }

    /** Button 2: start/stop building while the preview stays on. */
    private void toggleBuilding() {
        if (!isActive()) return;
        building = !building;
        info(building
            ? "Building STARTED - head stays still. Press " + startBuildingKey.get() + " again to stop."
            : "Building STOPPED - preview still on. Press " + startBuildingKey.get() + " to build again.");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) {
            stopRouting();
            return;
        }

        tick++;
        if (warnCooldown > 0) warnCooldown--;

        // Button 2, polled directly (v0.2.27): one press toggles
        // building, holding does not repeat. While a screen is open
        // (e.g. rebinding this very key in the GUI) never toggle, but
        // keep tracking the key so closing the screen with the key
        // still held does not count as a fresh press.
        boolean buildKeyPressed = startBuildingKey.get().isPressed();
        if (mc.currentScreen == null && buildKeyPressed && !buildKeyWasPressed) {
            toggleBuilding();
        }
        buildKeyWasPressed = buildKeyPressed;

        WorldSchematic schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null || !hasEnabledPlacement()) {
            stopRouting();
            routeTarget = null;
            nextTarget = null;
            highlightBlocks = List.of();
            warnThrottled("No enabled Litematica placement. Load and enable a schematic placement first.");
            return;
        }

        // v0.2.6: restore the Shift gate (removed in v0.2.3). The user
        // reported blocks being placed before Shift was held and not
        // matching the schematic; placing only while sneaking also stops
        // clicks from using interactive neighbour blocks instead of placing.
        // v0.2.19: always work out the exact next block first (so the
        // tracer ray can show it), then place that same block directly
        // while Shift is held. No pending queue, no spoofed look packet:
        // rotation handling is paused per user request 26/12 18:15, and
        // the old look-packet + 3-tick queue + same-tick slot swap-back
        // sequence was getting the player kicked ("Invalid sequence").
        // Preview (button 1) always shows features; placing only runs
        // after button 2 starts building. No Shift needed either way.
        updateNextTarget(schematicWorld);
        boolean sneakGateOpen = !requireSneak.get() || mc.player.isSneaking();
        if (building && sneakGateOpen) placeTick(schematicWorld);

        // No auto movement at all (user request): he moves himself.
        stopRouting();
        if (tick % 20 == 0) updateHud(schematicWorld);
        debugTick(schematicWorld);
    }

    /** Picks the exact next placeable block (visible face + hotbar item). */
    private void updateNextTarget(WorldSchematic schematicWorld) {
        attemptCooldownUntil.values().removeIf(until -> until <= tick);
        nextTarget = null;
        List<BlockPos> candidates = collectCandidates(schematicWorld);
        // Purple highlight set (reference video): the missing blocks in
        // range, capped so a huge schematic cannot flood the renderer.
        highlightBlocks = candidates.size() > 64
            ? List.copyOf(candidates.subList(0, 64)) : candidates;
        for (BlockPos pos : candidates) {
            if (attemptCooldownUntil.containsKey(pos)) continue;
            Item item = schematicWorld.getBlockState(pos).getBlock().asItem();
            if (item == Items.AIR) continue;
            if (!InvUtils.findInHotbar(item).found()) continue;
            nextTarget = pos;
            return;
        }
    }

    /**
     * Places {@link #nextTarget} with one ordinary vanilla interaction,
     * sent directly while Shift is held: select the hotbar slot if needed
     * (and leave it selected - no same-tick swap-back), interact once,
     * swing. No look/rotation packet is sent at all.
     */
    private boolean placeDirect(WorldSchematic schematicWorld, BlockPos pos) {
        if (mc.interactionManager == null) return false;
        if (!isMissing(schematicWorld, pos)) return false;
        Item desiredItem = schematicWorld.getBlockState(pos).getBlock().asItem();
        if (desiredItem == Items.AIR) return false;
        FindItemResult result = InvUtils.findInHotbar(desiredItem);
        if (!result.found()) return false;
        BlockHitResult hit = visiblePlaceHit(pos);
        if (hit == null) return false;
        if (result.slot() >= 0 && result.slot() <= 8 && result.slot() != mc.player.getInventory().getSelectedSlot()) InvUtils.swap(result.slot(), false);
        Vec3d eye = mc.player.getEyePos(); Vec3d c = hit.getPos();
        double dx=c.x-eye.x, dy=c.y-eye.y, dz=c.z-eye.z;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx*dx+dz*dz)));
        Rotations.rotate(yaw, pitch, 50, () -> {
            ActionResult a = mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            if (a.isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
        });
        return true;
    }

    private void placeTick(WorldSchematic schematicWorld) {
        if (nextTarget == null) return;
        // One placement per delay interval, measured between the actual
        // interactions sent to the server (minimum 10 ticks = 0.5s).
        int effectiveDelay = Math.max(delay.get(), 4);
        if (tick - lastPlaceTick < effectiveDelay) return;
        BlockPos pos = nextTarget;
        lastPlaceTick = tick;
        attemptCooldownUntil.put(pos, tick + ATTEMPT_COOLDOWN_TICKS);
        if (placeDirect(schematicWorld, pos)) placedCount++;
        nextTarget = null;
    }

    /**
     * Positions near the player where the schematic wants a block, the
     * real world is still replaceable, and the block can actually be
     * placed from here: within eye reach with a visible, unoccluded
     * support face (v0.2.17). Lowest first, then nearest, so lower
     * layers get support first. Floating or occluded positions are
     * excluded until the player moves somewhere they are reachable.
     */
    private List<BlockPos> collectCandidates(WorldSchematic schematicWorld) {
        BlockPos playerPos = mc.player.getBlockPos();
        int radius = (int) Math.ceil(range.get());
        double rangeSq = range.get() * range.get();
        Vec3d eye = mc.player.getEyePos();
        // Reach is measured from the eyes, like vanilla block
        // interaction, not from the feet - feet-based range let through
        // clicks the server then rejected as out of reach. Since v0.2.17
        // a candidate also needs a visible support face (see
        // visiblePlaceHit): in-range but occluded blocks are not placed.
        record Candidate(BlockPos pos, boolean hasSide, double distSq) {}
        List<Candidate> found = new ArrayList<>();

        // Only positions inside an enabled placement's sub-region boxes:
        // the schematic world can still hold blocks from disabled or other
        // placements, and placing those is "not according to the schematic".
        List<int[]> enabledBoxes = new ArrayList<>();
        for (SchematicPlacement placement : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
            if (!placement.isEnabled()) continue;
            for (Box box : placement.getSubRegionBoxes(SubRegionPlacement.RequiredEnabled.PLACEMENT_ENABLED).values()) {
                BlockPos p1 = box.getPos1();
                BlockPos p2 = box.getPos2();
                enabledBoxes.add(new int[]{
                    Math.min(p1.getX(), p2.getX()), Math.max(p1.getX(), p2.getX()),
                    Math.min(p1.getY(), p2.getY()), Math.max(p1.getY(), p2.getY()),
                    Math.min(p1.getZ(), p2.getZ()), Math.max(p1.getZ(), p2.getZ())});
            }
        }
        if (enabledBoxes.isEmpty()) return List.of();

        for (int x = playerPos.getX() - radius; x <= playerPos.getX() + radius; x++) {
            for (int y = playerPos.getY() - radius; y <= playerPos.getY() + radius; y++) {
                for (int z = playerPos.getZ() - radius; z <= playerPos.getZ() + radius; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    boolean inEnabledBox = false;
                    for (int[] b : enabledBoxes) {
                        if (x >= b[0] && x <= b[1] && y >= b[2] && y <= b[3] && z >= b[4] && z <= b[5]) {
                            inEnabledBox = true;
                            break;
                        }
                    }
                    if (!inEnabledBox) continue;
                    double distSq = eye.squaredDistanceTo(Vec3d.ofCenter(pos));
                    if (distSq > rangeSq) continue;
                    if (!isMissing(schematicWorld, pos)) continue;
                    // v0.2.17: in range is not enough - the support face
                    // must be visible/unoccluded from the eyes, otherwise
                    // this position is not placeable from here at all.
                    if (visiblePlaceHit(pos) == null) continue;
                    found.add(new Candidate(pos, true, distSq));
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

    /**
     * A genuinely clickable placement hit for {@code pos}, or {@code null}
     * when the block cannot be placed from the player's current position.
     * A neighbour block must provide the support face, that face must be
     * within reach of the eyes, and a ray from the eyes to the face must
     * hit that exact face first - if another block occludes it, or the
     * face points away from the player, the position is skipped instead
     * of clicking through blocks just because it is inside the range.
     */
    private BlockHitResult visiblePlaceHit(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();
        BlockHitResult best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Direction side : Direction.values()) {
            BlockPos neighbour = pos.offset(side);
            BlockState neighbourState = mc.world.getBlockState(neighbour);
            if (neighbourState.isAir() || neighbourState.isReplaceable()) continue;
            Vec3d faceCenter = Vec3d.ofCenter(pos).add(
                side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            double distSq = eye.squaredDistanceTo(faceCenter);
            if (distSq > rangeSq || distSq >= bestDistSq) continue;
            // Extend a hair past the face plane into the neighbour so the
            // ray registers that face; anything occluding it is hit first
            // and fails the exact block/face check below.
            Vec3d end = faceCenter.add(
                side.getOffsetX() * 0.02, side.getOffsetY() * 0.02, side.getOffsetZ() * 0.02);
            BlockHitResult ray = mc.world.raycast(new RaycastContext(
                eye, end, RaycastContext.ShapeType.OUTLINE,
                RaycastContext.FluidHandling.NONE, mc.player));
            if (ray.getType() != HitResult.Type.BLOCK) continue;
            if (!ray.getBlockPos().equals(neighbour)) continue;
            best = new BlockHitResult(ray.getPos(), side.getOpposite(), neighbour, false);
            bestDistSq = distSq;
        }
        return best;
    }

    /** Same block type placed, but orientation differs from the schematic (purple overlay). */
    private boolean isWrongOrientation(WorldSchematic schematicWorld, BlockPos pos) {
        BlockState desired = schematicWorld.getBlockState(pos);
        BlockState current = mc.world.getBlockState(pos);
        if (current.getBlock() != desired.getBlock()) return false;
        if (desired.contains(Properties.FACING) && current.contains(Properties.FACING)
            && desired.get(Properties.FACING) != current.get(Properties.FACING)) return true;
        if (desired.contains(Properties.HORIZONTAL_FACING) && current.contains(Properties.HORIZONTAL_FACING)
            && desired.get(Properties.HORIZONTAL_FACING) != current.get(Properties.HORIZONTAL_FACING)) return true;
        return desired.contains(Properties.AXIS) && current.contains(Properties.AXIS)
            && desired.get(Properties.AXIS) != current.get(Properties.AXIS);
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

        // Walk toward the target WITHOUT turning the head (user request:
        // head stays still, blocks still get placed). The desired walk
        // direction is expressed relative to the current facing and mapped
        // to the normal movement keys, diagonals included.
        // Minecraft yaw: 0 = +Z, 90 = -X; positive delta = target to the right.
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float yawDelta = MathHelper.wrapDegrees(desiredYaw - mc.player.getYaw());
        double rad = Math.toRadians(yawDelta);
        double forwardComponent = Math.cos(rad);
        double rightComponent = Math.sin(rad);

        routing = true;
        mc.options.forwardKey.setPressed(forwardComponent > 0.38);
        mc.options.backKey.setPressed(forwardComponent < -0.38);
        mc.options.rightKey.setPressed(rightComponent > 0.38);
        mc.options.leftKey.setPressed(rightComponent < -0.38);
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

    private void stopRouting() {
        if (!routing) return;
        routing = false;
        if (mc.options != null) {
            mc.options.forwardKey.setPressed(false);
            mc.options.backKey.setPressed(false);
            mc.options.leftKey.setPressed(false);
            mc.options.rightKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        // Outline/circle only while the module is active (user request).
        if (!isActive() || mc.player == null) return;
        // v0.2.28 (user request 26/12 20:31): placeable blocks are WHITE,
        // the exact next block to be placed is PINK.
        Color highlightSide = new Color(255, 255, 255, 70);
        Color highlightLine = new Color(255, 255, 255, 255);
        for (BlockPos pos : highlightBlocks) {
            if (pos.equals(nextTarget)) continue;
            event.renderer.box(pos, highlightSide, highlightLine, ShapeMode.Both, 0);
        }
        if (nextTarget != null) {
            // Pink filled box + ray from the crosshair centre (eye + look
            // direction) to the exact block that will be placed next.
            Vec3d eye = mc.player.getEyePos();
            Vec3d start = eye.add(mc.player.getRotationVec(1.0f).multiply(0.35));
            Vec3d centre = Vec3d.ofCenter(nextTarget);
            Color pinkSide = new Color(255, 105, 180, 90);
            Color pinkLine = new Color(255, 105, 180, 255);
            event.renderer.box(nextTarget, pinkSide, pinkLine, ShapeMode.Both, 0);
            event.renderer.line(start.x, start.y, start.z, centre.x, centre.y, centre.z, pinkLine);
        }
        if (!reachCircle.get()) return;
        double cx = mc.player.getX();
        double cy = mc.player.getY() + 0.05;
        double cz = mc.player.getZ();
        double r = range.get();
        // Light-blue reach circle, like the reference video.
        Color color = new Color(140, 200, 255, 220);
        int segments = 64;
        for (int i = 0; i < segments; i++) {
            double a1 = Math.PI * 2 * i / segments;
            double a2 = Math.PI * 2 * (i + 1) / segments;
            event.renderer.line(
                cx + Math.cos(a1) * r, cy, cz + Math.sin(a1) * r,
                cx + Math.cos(a2) * r, cy, cz + Math.sin(a2) * r, color);
        }
    }

    private void updateHud(WorldSchematic schematicWorld) {
        int total = 0;
        int missing = 0;
        int wrong = 0;
        String current = "-";
        double bestDistSq = Double.MAX_VALUE;
        for (SchematicPlacement placement : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
            if (!placement.isEnabled()) continue;
            for (Box box : placement.getSubRegionBoxes(SubRegionPlacement.RequiredEnabled.PLACEMENT_ENABLED).values()) {
                BlockPos p1 = box.getPos1();
                BlockPos p2 = box.getPos2();
                int minX = Math.min(p1.getX(), p2.getX());
                int maxX = Math.max(p1.getX(), p2.getX());
                int minY = Math.min(p1.getY(), p2.getY());
                int maxY = Math.max(p1.getY(), p2.getY());
                int minZ = Math.min(p1.getZ(), p2.getZ());
                int maxZ = Math.max(p1.getZ(), p2.getZ());
                for (int x = minX; x <= maxX; x++) {
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            BlockState desired = schematicWorld.getBlockState(pos);
                            if (desired.isAir()) continue;
                            total++;
                            if (isMissing(schematicWorld, pos) || isWrongOrientation(schematicWorld, pos)) {
                                if (isWrongOrientation(schematicWorld, pos)) wrong++;
                                missing++;
                                double distSq = mc.player.squaredDistanceTo(Vec3d.ofCenter(pos));
                                if (distSq < bestDistSq) {
                                    bestDistSq = distSq;
                                    current = desired.getBlock().getName().getString();
                                }
                            }
                        }
                    }
                }
            }
        }
        hudTotal = total;
        hudMissing = missing;
        hudWrong = wrong;
        hudCurrentBlock = current;
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (!isActive() || mc.player == null) return;
        String line1 = "Auto Printer: " + hudMissing + "/" + hudTotal + " remaining";
        String line2 = hudCurrentBlock + " | "
            + (building ? "BUILDING (press " + startBuildingKey.get() + " to stop)"
                        : "PREVIEW only (press " + startBuildingKey.get() + " to build)")
            + (nextTarget != null ? " | next " + nextTarget.getX() + "," + nextTarget.getY() + "," + nextTarget.getZ() : " | next -")
            + (hudWrong > 0 ? " | wrong-state " + hudWrong + " - break purple" : "");
        event.drawContext.fill(4, 4, 4 + Math.max(mc.textRenderer.getWidth(line1), mc.textRenderer.getWidth(line2)) + 8, 30, 0x88000000);
        event.drawContext.drawTextWithShadow(mc.textRenderer, line1, 8, 8, 0xFFFFFFFF);
        event.drawContext.drawTextWithShadow(mc.textRenderer, line2, 8, 19, 0xFF55FF55);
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
        return (building ? "building " : "preview ") + placedCount;
    }
}
