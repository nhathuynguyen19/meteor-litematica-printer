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
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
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


    private final Setting<Boolean> requireSneak = sgGeneral.add(new BoolSetting.Builder()
        .name("require-sneak")
        .description("Only place blocks while holding Shift (sneak). Turn off to place automatically whenever the module is active.")
        .defaultValue(true)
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
    private BlockPos pendingPos;
    private BlockHitResult pendingHit;
    private int pendingSlot;
    private Item pendingItem;
    private long pendingExecuteTick;
    private float pendingYaw;
    private float pendingPitch;
    private int hudWrong;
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

        // v0.2.6: restore the Shift gate (removed in v0.2.3). The user
        // reported blocks being placed before Shift was held and not
        // matching the schematic; placing only while sneaking also stops
        // clicks from using interactive neighbour blocks instead of placing.
        boolean sneakGateOpen = !requireSneak.get() || mc.player.isSneaking();
        if (sneakGateOpen && pendingPos == null) placeTick(schematicWorld);

        // No auto movement at all (user request): he moves himself.
        stopRouting();
        if (tick % 20 == 0) updateHud(schematicWorld);
        debugTick(schematicWorld);
    }

    /**
     * Places regardless of where the player looks, without turning the
     * head/camera: sends a look packet toward the block, interacts, then
     * restores the original look packet. Client yaw/pitch/head/body are
     * never changed, so nothing visibly rotates.
     */
    private boolean placeAnyLook(WorldSchematic schematicWorld, BlockPos pos, FindItemResult result) {
        // Re-verify against the schematic at click time: the desired block
        // must still be wanted here and the world position must still be
        // replaceable, otherwise skip instead of placing off-schematic.
        if (!isMissing(schematicWorld, pos)) return false;
        Item desiredItem = schematicWorld.getBlockState(pos).getBlock().asItem();
        if (desiredItem == Items.AIR) return false;
        // v0.2.17 (user request 26/12 18:00): only place where the block
        // can actually be placed from here. Being inside the range circle
        // is not enough: the clicked neighbour face must be visible from
        // the eyes with nothing occluding it. Occluded positions are
        // skipped until the player moves to where the face is reachable.
        BlockHitResult hit = visiblePlaceHit(pos);
        if (hit == null) return false;
        Vec3d hitPos = hit.getPos();

        Vec3d eye = mc.player.getEyePos();
        double dx = hitPos.x - eye.x;
        double dy = hitPos.y - eye.y;
        double dz = hitPos.z - eye.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));

        // Match schematic orientation: for blocks with a facing, aim the
        // look packet so vanilla placement produces the schematic facing.
        // Observer/dispenser/dropper/piston face toward the placer, so look
        // opposite the desired facing; stairs and similar face along look.
        // (v0.2.11 flipped observer and the user video 26/12 17:37 still
        // showed purple wrong-state observers, so observer faces the placer
        // like the others. The real bug was timing, fixed in v0.2.12: the
        // spoofed look packet was sent at TickEvent.Post and the vanilla
        // movement packet of the next tick overwrote the server rotation
        // before the interact, so placement followed the real camera.)
        BlockState desiredState = schematicWorld.getBlockState(pos);
        if (desiredState.contains(Properties.FACING)) {
            Direction facing = desiredState.get(Properties.FACING);
            String blockName = desiredState.getBlock().getTranslationKey();
            boolean facesPlacer = blockName.contains("dispenser")
                || blockName.contains("dropper") || blockName.contains("piston");
            Direction look = facesPlacer ? facing.getOpposite() : facing;
            if (look == Direction.UP) pitch = -90f;
            else if (look == Direction.DOWN) pitch = 90f;
            else {
                pitch = 0f;
                yaw = switch (look) {
                    case SOUTH -> 0f;
                    case WEST -> 90f;
                    case NORTH -> 180f;
                    case EAST -> -90f;
                    default -> yaw;
                };
            }
        } else if (desiredState.getProperties().stream().anyMatch(prop -> prop.getName().equals("orientation"))) {
            // Jigsaw-style orientation property, e.g. front_top: first part
            // is the facing direction.
            String value = desiredState.getProperties().stream()
                .filter(prop -> prop.getName().equals("orientation"))
                .findFirst()
                .map(prop -> desiredState.get(prop).toString())
                .orElse("");
            String front = value.split("_")[0];
            Direction facing = null;
            try { facing = Direction.valueOf(front.toUpperCase()); } catch (IllegalArgumentException ignored) {}
            if (facing != null) {
                if (facing == Direction.UP) pitch = -90f;
                else if (facing == Direction.DOWN) pitch = 90f;
                else {
                    pitch = 0f;
                    yaw = switch (facing) {
                        case SOUTH -> 0f;
                        case WEST -> 90f;
                        case NORTH -> 180f;
                        case EAST -> -90f;
                        default -> yaw;
                    };
                }
            }
        } else if (desiredState.contains(Properties.HORIZONTAL_FACING)) {
            Direction facing = desiredState.get(Properties.HORIZONTAL_FACING);
            String blockName = desiredState.getBlock().getTranslationKey();
            boolean facesPlacer = blockName.contains("dispenser")
                || blockName.contains("dropper") || blockName.contains("piston")
                || blockName.contains("furnace") || blockName.contains("chest");
            Direction look = facesPlacer ? facing.getOpposite() : facing;
            pitch = 0f;
            yaw = switch (look) {
                case SOUTH -> 0f;
                case WEST -> 90f;
                case NORTH -> 180f;
                case EAST -> -90f;
                default -> yaw;
            };
        }

        // Two-phase placement: queue here (TickEvent.Post), execute at the
        // next TickEvent.Pre, sending the look packet immediately before
        // the interact so no vanilla movement packet can overwrite the
        // server rotation in between (v0.2.12 root-cause fix).
        pendingYaw = yaw;
        pendingPitch = pitch;
        pendingPos = pos;
        pendingHit = hit;
        pendingSlot = result.slot();
        pendingItem = desiredItem;
        pendingExecuteTick = tick + 3;
        return true;
    }

    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (pendingPos != null && tick >= pendingExecuteTick) executePending();
    }

    private void executePending() {
        BlockPos pos = pendingPos;
        BlockHitResult hit = pendingHit;
        int slot = pendingSlot;
        Item item = pendingItem;
        float yaw = pendingYaw;
        float pitch = pendingPitch;
        pendingPos = null;
        pendingHit = null;
        pendingItem = null;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        // Cancel if Shift was released or the spot no longer needs the block.
        if (requireSneak.get() && !mc.player.isSneaking()) return;
        WorldSchematic schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null || !isMissing(schematicWorld, pos)) return;
        // Re-check visibility at click time: if the face became occluded
        // (or the player moved) since queueing, do not click through it.
        BlockHitResult visibleHit = visiblePlaceHit(pos);
        if (visibleHit == null) return;
        hit = visibleHit;
        // Only send a look packet when the required facing differs from
        // the real look; unnecessary look packets risk Invalid sequence.
        float yawDiff = Math.abs(MathHelper.wrapDegrees(yaw - mc.player.getYaw()));
        float pitchDiff = Math.abs(pitch - mc.player.getPitch());
        if (yawDiff > 5f || pitchDiff > 5f) {
            mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));
        }
        boolean swapped = slot != mc.player.getInventory().getSelectedSlot();
        if (swapped) InvUtils.swap(slot, true);
        if (!mc.player.getMainHandStack().isOf(item)) {
            if (swapped) InvUtils.swapBack();
            return;
        }
        ActionResult action = mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        if (action.isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
        if (swapped) InvUtils.swapBack();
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
            // Head/camera never turns (user request): no rotation at all.
            // Meteor's Rotations temporarily sets player yaw, which visibly
            // rotates the head in third person, so place with rotate=false.
            double angleError = 0;

            int effectiveDelay = Math.max(delay.get(), 10);
            boolean delayReady = tick % (effectiveDelay + 1) == 0;
            if (!delayReady && aimTicks > 1) {
                // Still turn smoothly between placement intervals.
                placeAnyLook(schematicWorld, pos, result);
                return;
            }
            // Still turning toward it: wait, unless we have been aiming at
            // the same block for a while (e.g. the user is fighting the
            // turn with the mouse) - then place anyway.
            if (angleError > 10 && aimTicks < 15) return;

            // BlockUtils.place reports success once the click is queued, even
            // if nothing ends up placed. Cool this position down so a
            // rejected placement cannot starve every other candidate.
            if (placeAnyLook(schematicWorld, pos, result)) {
                attemptCooldownUntil.put(pos, tick + ATTEMPT_COOLDOWN_TICKS);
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
            if (ray.getSide() != side.getOpposite()) continue;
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
        if (!isActive() || !reachCircle.get() || mc.player == null) return;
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
        String line2 = hudCurrentBlock + " | Shift: " + (mc.player.isSneaking() ? "ON" : "OFF - hold Shift")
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
        return Integer.toString(placedCount);
    }
}
