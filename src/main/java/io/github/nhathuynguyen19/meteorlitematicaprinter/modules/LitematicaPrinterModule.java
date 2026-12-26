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
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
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
import net.minecraft.registry.Registries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
    // v0.2.31 (President, 26/12 20:55): screenshots are easy to mix up,
    // so debug goes to the real log instead. This logger writes to
    // logs/latest.log (and to the terminal when the game is launched
    // from one) with INFO/WARN/ERROR levels, filterable by the name
    // "MeteorLitematicaPrinter". It never logs player name, server
    // address, account, or anything outside this mod's own state.
    // v0.2.32 (President, 26/12 21:00): the same debug lines are ALSO
    // saved to a dedicated file on the tester's machine,
    // logs/meteor-litematica-printer-debug.log, OVERWRITTEN (truncated)
    // every time the module is turned ON, i.e. each test run starts a
    // fresh file. Every line is flushed immediately, so it can be read
    // live from a terminal while the game runs, e.g. PowerShell:
    //   Get-Content "$env:APPDATA\.minecraft\logs\meteor-litematica-printer-debug.log" -Wait -Tail 100
    // (adjust the folder if the launcher uses a custom game directory;
    // the file header and the in-game message print the exact path).
    private static final Logger LOG = LoggerFactory.getLogger("MeteorLitematicaPrinter");
    private static final String DEBUG_LOG_FILE_NAME = "meteor-litematica-printer-debug.log";
    private static final DateTimeFormatter DEBUG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private BufferedWriter debugFileWriter;
    private Path debugFilePath;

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

    // v0.2.36 (user request 26/12 22:01): head stays exactly as it is
    // on screen, but blocks are still placed all around (360 degrees).
    // The look direction toward the block is sent to the server in the
    // normal movement packet (Meteor Rotations) and the client camera
    // is restored immediately, so the server sees the player looking at
    // the face being clicked while the visible head never moves.
    // Renamed to v3 so the old saved v2=false does not carry over.
    private final Setting<Boolean> keepHeadStill = sgGeneral.add(new BoolSetting.Builder()
        .name("keep-head-still-v4")
        .description("Head stays still on screen while placing 360 degrees around you. The server still receives the look direction toward each block.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Save INFO/WARN/ERROR debug lines to logs/meteor-litematica-printer-debug.log (overwritten each time the module is turned on) and to logs/latest.log, plus a chat status line every few seconds.")
        .defaultValue(true)
        .build()
    );


    // v0.2.37 (President, 26/12 22:15): one practical testcase per
    // suspected cause. Quan sets the number, does exactly the one
    // action printed in chat/log, and the mod measures what happened
    // (snapshot at attempt + server confirm/reject) and logs a
    // TESTCASE_RESULT verdict for that cause. 0 = normal building.
    // 1 manual baseline, 2 look direction, 3 packet order/speed,
    // 4 reach/line-of-sight, 5 face/block-state, 6 hotbar desync,
    // 7 movement, 8 protection/claim, 9 version/protocol.
    private final Setting<Integer> debugTestcase = sgGeneral.add(new IntSetting.Builder()
        .name("debug-testcase")
        .description("0=off/normal. 1=manual baseline (place 1 by hand). 2=look direction. 3=packet order/speed. 4=reach/LOS. 5=face/state. 6=hotbar desync. 7=movement. 8=protection/claim. 9=version/protocol. One attempt only, then auto-stop; verdict in debug log TESTCASE_RESULT.")
        .defaultValue(0)
        .range(0, 9)
        .sliderMax(9)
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
    // v0.2.36: server-confirmation gate. After placing, the SAME block
    // stays pending and no next block is attempted until the server has
    // accepted it: the placed block must still be present in the world
    // CONFIRM_TICKS after the interaction (long enough for a server
    // rejection/correction packet to remove the client-predicted block).
    // If it disappears, the same position is retried, never skipped.
    private static final int CONFIRM_TICKS = 10;
    private BlockPos pendingPos;
    private Block pendingBlock;
    /** Tick the interaction was sent; -1 = waiting to (re)try. */
    private long pendingPlacedTick = -1;
    private long pendingRetryTick;
    private int pendingAttempts;
    /** True while a Rotations callback for pendingPos is queued. */
    private boolean rotationQueued;
    /** v0.2.38: a directional-block slot swap already happened for pendingPos. */
    private boolean swappedForPending;
    // v0.2.37 testcase measurement state (one attempt per run).
    private boolean tcDone;
    private String tcSnapshot = "";
    private long tcAttemptTick = -1;
    private double tcYawDelta;
    private double tcEyeDistHit;
    private double tcSpeed;
    private boolean tcSwapped;
    private boolean tcSupportClickable;
    private String tcManualItem = "";
    private int tcManualCount = -1;
    private int tcManualSlot = -1;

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
        clearPending("ACTIVATE");
        openDebugFile();
        tcDone = false;
        tcSnapshot = "";
        tcManualCount = -1;
        logInfo("[MLP] INFO event=ACTIVATE state=PREVIEW version=0.2.39 range={} delayTicks={} debug={} holdShiftToPlace={} keepHeadStill={} buildKey={} testcase={}",
            range.get(), delay.get(), debug.get(), requireSneak.get(), keepHeadStill.get(), startBuildingKey.get(), debugTestcase.get());
        if (debugTestcase.get() > 0) {
            logInfo("[MLP] INFO event=TESTCASE_READY tc={} name={} instruction={}", debugTestcase.get(), testcaseName(), testcaseInstruction());
            info("TESTCASE " + debugTestcase.get() + " " + testcaseName() + ": " + testcaseInstruction());
        }
        info("Debug log saved to logs/" + DEBUG_LOG_FILE_NAME + " (overwritten this test). Read it in PowerShell: Get-Content \"$env:APPDATA\\.minecraft\\logs\\" + DEBUG_LOG_FILE_NAME + "\" -Wait -Tail 100");
        info("Preview ON - features shown, not building yet. Press " + startBuildingKey.get()
            + " to start building. Both keys are customizable (not fixed): preview key = module keybind at the top of the module screen, build key = start-building-key, first setting - click it and press any key you want.");
    }

    @Override
    public void onDeactivate() {
        logInfo("[MLP] INFO event=DEACTIVATE placedAttemptsAccepted={} ticks={}", placedCount, tick);
        clearPending("DEACTIVATE");
        closeDebugFile();
        building = false;
        buildKeyWasPressed = false;
        stopRouting();
        routeTarget = null;
        nextTarget = null;
        highlightBlocks = List.of();
    }


    // --- v0.2.32 dedicated debug file (overwritten each test) ---
    private void openDebugFile() {
        closeDebugFile();
        try {
            Path logsDir = mc.runDirectory.toPath().resolve("logs");
            Files.createDirectories(logsDir);
            debugFilePath = logsDir.resolve(DEBUG_LOG_FILE_NAME);
            debugFileWriter = Files.newBufferedWriter(debugFilePath, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            debugFileWriter.write("# MeteorLitematicaPrinter debug log v0.2.39 - overwritten every time the module is turned ON (each test)");
            debugFileWriter.newLine();
            debugFileWriter.write("# Started: " + LocalDateTime.now().format(DEBUG_TIME) + "  File: " + debugFilePath.toAbsolutePath());
            debugFileWriter.newLine();
            debugFileWriter.write("# Read live in PowerShell: Get-Content \"" + debugFilePath.toAbsolutePath() + "\" -Wait -Tail 100");
            debugFileWriter.newLine();
            debugFileWriter.write("# Errors/warnings only: Select-String -Path \"" + debugFilePath.toAbsolutePath() + "\" -Pattern 'ERROR|WARN'");
            debugFileWriter.newLine();
            if (!debug.get()) {
                debugFileWriter.write("# NOTE: debug setting is OFF, so no debug lines will follow. Turn debug ON in the module settings and re-activate.");
                debugFileWriter.newLine();
            }
            debugFileWriter.flush();
        } catch (IOException | RuntimeException e) {
            // Never let log-file trouble break the module; latest.log still has the lines.
            LOG.warn("[MLP] WARN event=DEBUG_FILE_OPEN_FAILED error={}", e.toString());
            debugFileWriter = null;
        }
    }

    private void closeDebugFile() {
        if (debugFileWriter == null) return;
        try {
            debugFileWriter.write("# Ended: " + LocalDateTime.now().format(DEBUG_TIME));
            debugFileWriter.newLine();
            debugFileWriter.close();
        } catch (IOException ignored) {
        }
        debugFileWriter = null;
    }

    private synchronized void writeDebugFile(String level, String message) {
        if (debugFileWriter == null || !debug.get()) return;
        try {
            debugFileWriter.write("[" + LocalDateTime.now().format(DEBUG_TIME) + "] [" + level + "] " + message);
            debugFileWriter.newLine();
            debugFileWriter.flush(); // live-readable from terminal; survives a crash
        } catch (IOException ignored) {
        }
    }

    private static String formatDebug(String pattern, Object... args) {
        StringBuilder out = new StringBuilder();
        int arg = 0;
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) == '{' && i + 1 < pattern.length() && pattern.charAt(i + 1) == '}' && arg < args.length) {
                out.append(String.valueOf(args[arg++]));
                i++;
            } else {
                out.append(pattern.charAt(i));
            }
        }
        if (arg < args.length && args[args.length - 1] instanceof Throwable t) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            out.append(System.lineSeparator()).append(sw);
        }
        return out.toString();
    }

    private void logInfo(String pattern, Object... args) {
        LOG.info(pattern, args);
        writeDebugFile("INFO", "{\"bucket100ms\":" + (System.currentTimeMillis()/100*100) + ",\"level\":\"INFO\",\"msg\":\"" + formatDebug(pattern,args).replace("\\","\\\\").replace("\"","\\\"") + "\"}");
    }

    private void logWarn(String pattern, Object... args) {
        LOG.warn(pattern, args);
        writeDebugFile("WARN", formatDebug(pattern, args));
    }

    private void logError(String pattern, Object... args) {
        LOG.error(pattern, args);
        writeDebugFile("ERROR", formatDebug(pattern, args));
    }

    // --- v0.2.37 guided testcases: one cause, one action, measured ---
    private String testcaseName() {
        return switch (debugTestcase.get()) {
            case 1 -> "MANUAL_BASELINE";
            case 2 -> "LOOK_DIRECTION";
            case 3 -> "PACKET_ORDER_SPEED";
            case 4 -> "REACH_LINE_OF_SIGHT";
            case 5 -> "FACE_BLOCK_STATE";
            case 6 -> "HOTBAR_DESYNC";
            case 7 -> "MOVEMENT";
            case 8 -> "PROTECTION_CLAIM";
            case 9 -> "VERSION_PROTOCOL";
            default -> "OFF";
        };
    }

    private String testcaseInstruction() {
        return switch (debugTestcase.get()) {
            case 1 -> "Building OFF. Stand still, look at the exact spot, place ONE block BY HAND. Mod only measures.";
            case 2 -> "Stand still, turn head 90-180 degrees AWAY from the pink block, press build key once. Mod places 1, then stops.";
            case 3 -> "Stand still facing the pink block, press build key once. Only 1 attempt at the current delay, then stops.";
            case 4 -> "Stand as FAR as possible while pink block still shows (near max range), face it, press build key once.";
            case 5 -> "Pink block whose support is a chest/door/button if possible, do NOT sneak, press build key once.";
            case 6 -> "DIRECTIONAL block (piston/observer) in hotbar but select a DIFFERENT slot first, press build key once (mod swaps slot, waits, then places). Normal blocks never swap: hold the correct block.";
            case 7 -> "Keep WALKING (do not stop) and press build key once while moving past the pink block.";
            case 8 -> "Same spot as testcase 1 (manual worked there). Press build key once; if server rejects despite all local checks passing, protection/claim is suspected.";
            case 9 -> "On this server press build key once facing the pink block. Compare with same action in singleplayer (set testcase 9 again there).";
            default -> "";
        };
    }

    private String testcaseVerdict(boolean confirmed) {
        int tc = debugTestcase.get();
        if (confirmed) return "cause ruled OUT under these exact conditions (server accepted the block)";
        return switch (tc) {
            case 2 -> Math.abs(tcYawDelta) > 90
                ? "SUSPECT look-direction/anticheat: rejected with head-to-target yawDelta=" + String.format(java.util.Locale.ROOT, "%.1f", tcYawDelta)
                : "look-direction UNLIKELY: rejected even with small yawDelta=" + String.format(java.util.Locale.ROOT, "%.1f", tcYawDelta);
            case 3 -> "SUSPECT packet order/speed or server interaction rules: single slow attempt still rejected; compare delayTicks in snapshot";
            case 4 -> tcEyeDistHit > 4.3
                ? "SUSPECT reach: eye-to-hit distance " + String.format(java.util.Locale.ROOT, "%.2f", tcEyeDistHit) + " near/over server reach"
                : "reach/LOS UNLIKELY: eye-to-hit distance only " + String.format(java.util.Locale.ROOT, "%.2f", tcEyeDistHit) + " with clear ray";
            case 5 -> tcSupportClickable
                ? "SUSPECT face/block-state: support block is clickable (chest/door/button type)"
                : "face/block-state UNLIKELY: normal support face was clicked";
            case 6 -> tcSwapped
                ? "SUSPECT hotbar desync: slot was swapped in the same interaction and server rejected"
                : "hotbar desync UNLIKELY: no slot swap happened and server still rejected";
            case 7 -> tcSpeed > 0.08
                ? "SUSPECT movement: rejected while moving, horizontal speed=" + String.format(java.util.Locale.ROOT, "%.3f", tcSpeed)
                : "movement UNLIKELY: player was nearly still, speed=" + String.format(java.util.Locale.ROOT, "%.3f", tcSpeed);
            case 8 -> "SUSPECT protection/claim/region: all local checks passed, server still rejected; compare testcase 1 manual at same spot";
            case 9 -> "INCONCLUSIVE alone: rejected on this server; if testcase 9 confirms in singleplayer but rejects here, suspect server version/protocol/anticheat";
            default -> "rejected; see snapshot";
        };
    }

    /** Logs the measured verdict and stops after exactly one attempt. */
    private void finishTestcase(boolean confirmed, String outcome) {
        if (debugTestcase.get() <= 1 || tcDone) return;
        tcDone = true;
        logInfo("[MLP] INFO event=TESTCASE_RESULT tc={} name={} outcome={} verdict={} snapshot=[{}]",
            debugTestcase.get(), testcaseName(), outcome, testcaseVerdict(confirmed), tcSnapshot);
        info("TESTCASE " + debugTestcase.get() + " " + testcaseName() + " " + outcome + " - " + testcaseVerdict(confirmed)
            + " | Next: set debug-testcase to " + Math.min(9, debugTestcase.get() + 1) + ", turn module off/on, do that one action. Send the debug log.");
        building = false;
    }

    /** TC1: detect Quan placing one block by hand via item-count drop. */
    private void manualTestcaseTick() {
        if (debugTestcase.get() != 1 || tcDone || building) return;
        var stack = mc.player.getMainHandStack();
        String item = String.valueOf(Registries.ITEM.getId(stack.getItem()));
        int count = stack.getCount();
        int slot = mc.player.getInventory().getSelectedSlot();
        if (tcManualCount >= 0 && item.equals(tcManualItem) && slot == tcManualSlot && count == tcManualCount - 1) {
            tcDone = true;
            String pos = "-";
            if (mc.crosshairTarget instanceof BlockHitResult bhr) pos = String.valueOf(bhr.getBlockPos());
            logInfo("[MLP] INFO event=TESTCASE_RESULT tc=1 name=MANUAL_BASELINE outcome=MANUAL_PLACED item={} countBefore={} countAfter={} slot={} crosshairBlock={} headYaw={} headPitch={} playerPos={} verdict=server accepts manual placement here; if mod testcase 8 rejects at same spot, protection alone is ruled out",
                item, tcManualCount, count, slot, pos,
                String.format(java.util.Locale.ROOT, "%.2f", mc.player.getYaw()),
                String.format(java.util.Locale.ROOT, "%.2f", mc.player.getPitch()),
                mc.player.getBlockPos());
            info("TESTCASE 1 MANUAL_BASELINE done: manual placement measured. Next: set debug-testcase=2, module off/on.");
        }
        tcManualItem = item;
        tcManualCount = count;
        tcManualSlot = slot;
    }

    /** Button 2: start/stop building while the preview stays on. */
    private void toggleBuilding() {
        if (!isActive()) return;
        building = !building;
        if (!building) clearPending("BUILD_STOP");
        if (building && debugTestcase.get() > 0) {
            tcDone = false;
            tcSnapshot = "";
            logInfo("[MLP] INFO event=TESTCASE_START tc={} name={} instruction={}", debugTestcase.get(), testcaseName(), testcaseInstruction());
            info("TESTCASE " + debugTestcase.get() + " " + testcaseName() + ": " + testcaseInstruction());
            if (debugTestcase.get() == 1) info("TC1 measures manual placement only - press build key again to stop, then place 1 block by hand.");
        }
        logInfo("[MLP] INFO event={} placedAttemptsAccepted={}", building ? "BUILD_START" : "BUILD_STOP", placedCount);
        info(building
            ? "Building STARTED - head stays still, placing 360, waiting for server to accept each block. Press " + startBuildingKey.get() + " again to stop."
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
        manualTestcaseTick();
        boolean sneakGateOpen = !requireSneak.get() || mc.player.isSneaking();
        if (building) checkPendingConfirmation(schematicWorld);
        // TC1 is manual-only; other testcases stop after one attempt.
        if (building && sneakGateOpen && debugTestcase.get() != 1 && !tcDone) placeTick(schematicWorld);

        // No auto movement at all (user request): he moves himself.
        stopRouting();
        if (tick % 20 == 0) updateHud(schematicWorld);
        debugTick(schematicWorld);
    }

    /** Picks the exact next placeable block (visible face + hotbar item). */
    private void updateNextTarget(WorldSchematic schematicWorld) {
        attemptCooldownUntil.values().removeIf(until -> until <= tick);
        nextTarget = null;
        // v0.2.36: while a block is waiting for server acceptance it
        // remains the one and only target (pink); never move on early.
        if (pendingPos != null) {
            nextTarget = pendingPos;
            highlightBlocks = List.of(pendingPos);
            return;
        }
        List<BlockPos> candidates = collectCandidates(schematicWorld);
        // Purple highlight set (reference video): the missing blocks in
        // range, capped so a huge schematic cannot flood the renderer.
        highlightBlocks = candidates.size() > 64
            ? List.copyOf(candidates.subList(0, 64)) : candidates;
        for (BlockPos pos : candidates) {
            if (attemptCooldownUntil.containsKey(pos)) continue;
            // v0.2.38 (Quan, 26/12 22:29, confirmed 22:31): normal blocks
            // are NEVER hotbar-swapped - the player holds the correct
            // block and only matching schematic positions are placed.
            // Only directional blocks (piston/observer/facing/axis) may
            // swap the selected hotbar slot.
            BlockState desiredState = schematicWorld.getBlockState(pos);
            if (!canPlaceWithHeldOrSwap(desiredState)) continue;
            // Directional: only target it when an aim from here places it
            // with exactly the schematic direction (see chooseAim).
            if ((isDirectional(desiredState) || desiredState.contains(Properties.BLOCK_HALF))
                && chooseAim(pos, desiredState) == null) continue;
            nextTarget = pos;
            return;
        }
    }

    /** Directional = schematic state carries facing/horizontal-facing/axis. */
    private boolean isDirectional(BlockState state) {
        return state.contains(Properties.FACING)
            || state.contains(Properties.HORIZONTAL_FACING)
            || state.contains(Properties.AXIS);
    }

    /** Hotbar slot 0-8 holding item, or -1. Offhand never counts. */
    private int hotbarSlotOf(Item item) {
        for (int i = 0; i <= 8; i++) {
            if (mc.player.getInventory().getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    private boolean canPlaceWithHeldOrSwap(BlockState desired) {
        Item item = desired.getBlock().asItem();
        if (item == Items.AIR) return false;
        if (isDirectional(desired)) return hotbarSlotOf(item) >= 0;
        return mc.player.getMainHandStack().isOf(item);
    }

    /**
     * Places {@link #nextTarget} with one ordinary vanilla interaction,
     * sent directly while Shift is held: select the hotbar slot if needed
     * (and leave it selected - no same-tick swap-back), interact once,
     * swing. No look/rotation packet is sent at all.
     */
    private boolean placeDirect(WorldSchematic schematicWorld, BlockPos pos) {
        BlockState desired = schematicWorld.getBlockState(pos);
        String blockId = String.valueOf(Registries.BLOCK.getId(desired.getBlock()));
        if (mc.interactionManager == null) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=NO_INTERACTION_MANAGER pos={} block={}", pos, blockId);
            return false;
        }
        if (!isMissing(schematicWorld, pos)) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=NOT_MISSING_ANYMORE pos={} block={} current={}",
                pos, blockId, Registries.BLOCK.getId(mc.world.getBlockState(pos).getBlock()));
            return false;
        }
        Item desiredItem = desired.getBlock().asItem();
        if (desiredItem == Items.AIR) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=NO_ITEM_FORM pos={} block={}", pos, blockId);
            return false;
        }
        boolean directional = isDirectional(desired);
        int hotbarSlot = hotbarSlotOf(desiredItem);
        if (!directional && !mc.player.getMainHandStack().isOf(desiredItem)) {
            // v0.2.38: no hotbar swap for normal blocks. Hold the correct
            // block first; schematic only decides position + which block.
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=HELD_ITEM_MISMATCH_NO_SWAP pos={} block={} item={} mainHand={} hint=hold_correct_block_then_place",
                pos, blockId, Registries.ITEM.getId(desiredItem),
                Registries.ITEM.getId(mc.player.getMainHandStack().getItem()));
            return false;
        }
        if (directional && hotbarSlot < 0) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=ITEM_NOT_IN_HOTBAR pos={} block={} item={}",
                pos, blockId, Registries.ITEM.getId(desiredItem));
            return false;
        }
        if (directional && hotbarSlot != mc.player.getInventory().getSelectedSlot()) {
            // Directional blocks may swap, but NEVER swap+place in the
            // same tick: select the slot now, place on a later attempt
            // (placeTick delay gate) after the server has the held item.
            if (!pos.equals(pendingPos)) {
                pendingPos = pos;
                pendingBlock = desired.getBlock();
                pendingAttempts = 0;
                swappedForPending = false;
            }
            int fromSlot = mc.player.getInventory().getSelectedSlot();
            InvUtils.swap(hotbarSlot, false);
            swappedForPending = true;
            pendingPlacedTick = -1;
            pendingRetryTick = tick + 3;
            logInfo("[MLP] INFO event=SLOT_SWAP_DIRECTIONAL_WAIT pos={} block={} fromSlot={} toSlot={} mainHandAfter={} hint=placing_on_next_attempt_not_same_tick",
                pos, blockId, fromSlot, hotbarSlot,
                Registries.ITEM.getId(mc.player.getMainHandStack().getItem()));
            return true;
        }
        if (!BlockUtils.canPlaceBlock(pos, true, desired.getBlock())) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=CANNOT_PLACE_ENTITY_OR_STATE pos={} block={} hint=move_away_from_target_block", pos, blockId);
            return false;
        }
        // v0.2.38: aim is chosen so the simulated vanilla placement state
        // equals the schematic direction; no such aim = do not place wrong.
        AimChoice aim = chooseAim(pos, desired);
        if (aim == null) {
            logWarn("[MLP] WARN event=PLACE_BLOCKED reason=ORIENTATION_NOT_REACHABLE_FROM_HERE pos={} block={} desiredState={} playerPos={} hint=move_to_a_side_where_aim_matches_schematic_direction",
                pos, blockId, desired, mc.player.getBlockPos());
            return false;
        }
        BlockHitResult hit = aim.hit();
        int selectedBefore = mc.player.getInventory().getSelectedSlot();
        // v0.2.36: use Meteor's normalized yaw/pitch (continuous from the
        // current head yaw). The old raw atan2 yaw could snap ~360 degrees
        // in one movement packet (e.g. head 170 -> target -170), which
        // servers/anticheat can reject, so no block was placed on server.
        double yaw = aim.yaw();
        double pitch = aim.pitch();
        logInfo("[MLP] INFO event=PLACE_ATTEMPT pos={} block={} item={} directional={} desiredState={} simulatedState={} hotbarSlot={} selectedSlotBefore={} mainHand={} swappedForPending={} hitNeighbour={} hitFace={} hitPoint={} serverYaw={} serverPitch={} headYaw={} headPitch={} keepHeadStill={} attempt={} playerPos={}",
            pos, blockId, Registries.ITEM.getId(desiredItem), directional, desired, aim.simulated(), hotbarSlot, selectedBefore,
            Registries.ITEM.getId(mc.player.getMainHandStack().getItem()), swappedForPending,
            hit.getBlockPos(), hit.getSide(), hit.getPos(),
            String.format(java.util.Locale.ROOT, "%.2f", yaw),
            String.format(java.util.Locale.ROOT, "%.2f", pitch),
            String.format(java.util.Locale.ROOT, "%.2f", mc.player.getYaw()),
            String.format(java.util.Locale.ROOT, "%.2f", mc.player.getPitch()),
            keepHeadStill.get(), pendingAttempts + 1,
            mc.player.getBlockPos());
        if (debugTestcase.get() > 1 && !tcDone) {
            tcAttemptTick = tick;
            tcYawDelta = MathHelper.wrapDegrees((float) (yaw - mc.player.getYaw()));
            tcEyeDistHit = mc.player.getEyePos().distanceTo(hit.getPos());
            Vec3d vel = mc.player.getVelocity();
            tcSpeed = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
            tcSwapped = swappedForPending;
            Block support = mc.world.getBlockState(hit.getBlockPos()).getBlock();
            tcSupportClickable = BlockUtils.isClickable(support);
            tcSnapshot = String.format(java.util.Locale.ROOT,
                "pos=%s block=%s yawDelta=%.1f pitchDelta=%.1f eyeDistHit=%.2f range=%.2f support=%s supportClickable=%s hitFace=%s selectedBefore=%d hotbarSlot=%d swapped=%s mainHandBefore=%s x%d speed=%.3f onGround=%s sneaking=%s delayTicks=%d ticksSinceLastPlace=%d keepHeadStill=%s singleplayer=%s clientMc=1.21.11",
                pos, blockId, tcYawDelta, pitch - mc.player.getPitch(), tcEyeDistHit, range.get(),
                Registries.BLOCK.getId(support), tcSupportClickable, hit.getSide(),
                selectedBefore, hotbarSlot, tcSwapped,
                Registries.ITEM.getId(mc.player.getMainHandStack().getItem()),
                mc.player.getMainHandStack().getCount(), tcSpeed,
                mc.player.isOnGround(), mc.player.isSneaking(),
                Math.max(delay.get(), 20), tick - lastPlaceTick,
                keepHeadStill.get(), mc.isInSingleplayer());
            logInfo("[MLP] INFO event=TESTCASE_SNAPSHOT tc={} name={} {}", debugTestcase.get(), testcaseName(), tcSnapshot);
        }
        // This position becomes the pending block: nothing else is
        // attempted until the server accepts it (see
        // checkPendingConfirmation). Retries keep the same position.
        if (!pos.equals(pendingPos)) {
            pendingPos = pos;
            pendingBlock = desired.getBlock();
            pendingAttempts = 0;
            swappedForPending = false;
        }
        pendingPlacedTick = -1;
        Runnable interact = () -> {
            rotationQueued = false;
            if (!building || mc.player == null || mc.world == null) return;
            AimChoice freshAim = chooseAim(pos, desired);
            if (freshAim == null) {
                logWarn("[MLP] WARN event=PLACE_BLOCKED reason=ORIENTATION_NOT_REACHABLE_AT_INTERACT pos={} block={} desiredState={}", pos, blockId, desired);
                pendingRetryTick = tick + 10;
                return;
            }
            BlockHitResult freshHit = freshAim.hit();
            // v0.2.38: never swap at interact time. Normal blocks must
            // already be in hand; directional blocks were swapped on an
            // earlier attempt and the slot must still be selected.
            if (!mc.player.getMainHandStack().isOf(desiredItem)) {
                logWarn("[MLP] WARN event=PLACE_BLOCKED reason=HELD_ITEM_MISMATCH_AT_INTERACT_NO_SWAP pos={} block={} mainHand={} hint=hold_correct_block_then_place",
                    pos, blockId, Registries.ITEM.getId(mc.player.getMainHandStack().getItem()));
                pendingRetryTick = tick + 10;
                return;
            }
            pendingAttempts++;
            try {
                ActionResult a = mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, freshHit);
                if (a.isAccepted()) {
                    mc.player.swingHand(Hand.MAIN_HAND);
                    pendingPlacedTick = tick;
                    logInfo("[MLP] INFO event=PLACE_SENT_WAITING_SERVER result={} pos={} block={} attempt={} confirmTicks={}",
                        a, pos, blockId, pendingAttempts, CONFIRM_TICKS);
                    if (debugTestcase.get() > 1 && !tcDone) {
                        tcSnapshot += String.format(java.util.Locale.ROOT,
                            " interactTickDelta=%d selectedAfterSwap=%d mainHandAfter=%s x%d",
                            tick - tcAttemptTick, mc.player.getInventory().getSelectedSlot(),
                            Registries.ITEM.getId(mc.player.getMainHandStack().getItem()),
                            mc.player.getMainHandStack().getCount());
                        logInfo("[MLP] INFO event=TESTCASE_SENT tc={} {}", debugTestcase.get(), tcSnapshot);
                    }
                } else {
                    pendingRetryTick = tick + 10;
                    logWarn("[MLP] WARN event=PLACE_RESULT result={} accepted=false pos={} block={} hint=retrying_same_block", a, pos, blockId);
                    if (debugTestcase.get() > 1 && !tcDone) {
                        clearPending("TESTCASE_NOT_ACCEPTED");
                        finishTestcase(false, "CLIENT_NOT_ACCEPTED");
                    }
                }
            } catch (Throwable t) {
                pendingRetryTick = tick + 10;
                logError("[MLP] ERROR event=PLACE_EXCEPTION pos={} block={} error={}", pos, blockId, t.toString(), t);
            }
        };
        if (keepHeadStill.get()) {
            // Head/camera never move on screen: Meteor sends the look
            // direction in the movement packet, runs the interaction
            // right after that packet, then restores the client rotation.
            rotationQueued = true;
            Rotations.rotate(yaw, pitch, 100, interact);
        } else {
            mc.player.setYaw((float) yaw); mc.player.setHeadYaw((float) yaw);
            mc.player.setBodyYaw((float) yaw); mc.player.setPitch((float) pitch);
            interact.run();
        }
        return true;
    }

    private void placeTick(WorldSchematic schematicWorld) {
        if (nextTarget == null || rotationQueued) return;
        // v0.2.36: a block already sent to the server blocks everything
        // else until it is confirmed accepted or seen rejected.
        if (pendingPos != null && pendingPlacedTick >= 0) return;
        if (pendingPos != null && tick < pendingRetryTick) return;
        // One placement per delay interval, measured between the actual
        // interactions sent to the server (minimum 20 ticks = 1s).
        int effectiveDelay = Math.max(delay.get(), 20);
        if (tick - lastPlaceTick < effectiveDelay) return;
        BlockPos pos = nextTarget;
        lastPlaceTick = tick;
        placeDirect(schematicWorld, pos);
    }

    /**
     * v0.2.36 server-acceptance gate: the pending block is only done
     * when it is still present CONFIRM_TICKS after being sent (a server
     * rejection removes the client-predicted block well within that
     * window). If it vanished, the same position is retried; the next
     * block is never attempted before acceptance. The pending block is
     * only released without acceptance if it can no longer be placed
     * from here at all (out of reach / item gone / schematic changed).
     */
    private void checkPendingConfirmation(WorldSchematic schematicWorld) {
        if (pendingPos == null) return;
        if (pendingPlacedTick < 0) {
            // Waiting to retry: only give up on this block if it can no
            // longer be placed from here at all.
            double maxDist = range.get() + 2.0;
            if (mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pendingPos)) > maxDist * maxDist
                || schematicWorld.getBlockState(pendingPos).getBlock() != pendingBlock) {
                clearPending("NO_LONGER_PLACEABLE_FROM_HERE");
            }
            return;
        }
        Block current = mc.world.getBlockState(pendingPos).getBlock();
        if (current == pendingBlock) {
            if (tick - pendingPlacedTick >= CONFIRM_TICKS) {
                logInfo("[MLP] INFO event=SERVER_CONFIRMED pos={} block={} attempts={} waitedTicks={}",
                    pendingPos, Registries.BLOCK.getId(pendingBlock), pendingAttempts, tick - pendingPlacedTick);
                placedCount++;
                clearPending("SERVER_CONFIRMED");
                lastPlaceTick = tick;
                finishTestcase(true, "SERVER_CONFIRMED");
            }
            return;
        }
        if (tick - pendingPlacedTick >= 3) {
            // Predicted block was removed: server did not accept it.
            logWarn("[MLP] WARN event=SERVER_REJECTED pos={} block={} current={} attempt={} hint=retrying_same_block_before_next",
                pendingPos, Registries.BLOCK.getId(pendingBlock),
                Registries.BLOCK.getId(current), pendingAttempts);
            if (debugTestcase.get() > 1 && !tcDone) {
                // One measured attempt only: no retry inside a testcase.
                clearPending("TESTCASE_REJECTED");
                finishTestcase(false, "SERVER_REJECTED");
                lastPlaceTick = tick;
                return;
            }
            pendingPlacedTick = -1;
            pendingRetryTick = tick + 10;
            lastPlaceTick = tick;
            if (pendingAttempts >= 5) {
                // v0.2.36: do not stick forever on one block the server
                // keeps rejecting (claim/protection/region, entity in the
                // way, ...). Cool it down, place other blocks meanwhile,
                // and retry it later. Still never moves on before the
                // server accepts a normally-placeable block.
                attemptCooldownUntil.put(pendingPos, tick + 200);
                logWarn("[MLP] WARN event=PENDING_GIVE_UP_TEMPORARILY pos={} attempts={} cooldownTicks=200 hint=check_claim_protection_or_send_debug_log", pendingPos, pendingAttempts);
                info("Server rejected the same block 5 times - skipping it for ~10s and placing other blocks. If nothing places on this server, check claim/protection and send logs/" + DEBUG_LOG_FILE_NAME);
                clearPending("REJECTED_5_TIMES_COOLDOWN");
            }
        }
    }

    private void clearPending(String reason) {
        if (pendingPos != null) {
            logInfo("[MLP] INFO event=PENDING_CLEARED reason={} pos={} attempts={}", reason, pendingPos, pendingAttempts);
        }
        pendingPos = null;
        pendingBlock = null;
        pendingPlacedTick = -1;
        pendingRetryTick = 0;
        pendingAttempts = 0;
        rotationQueued = false;
        swappedForPending = false;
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
                    // v0.2.36: skip positions intersecting an entity (e.g.
                    // the player's own body) - the server always rejects
                    // those and the pending gate would stick forever.
                    if (!BlockUtils.canPlaceBlock(pos, true, schematicWorld.getBlockState(pos).getBlock())) continue;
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
        List<BlockHitResult> hits = visiblePlaceHits(pos);
        return hits.isEmpty() ? null : hits.get(0);
    }

    /** All visible support faces for pos, nearest first. */
    private List<BlockHitResult> visiblePlaceHits(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();
        List<BlockHitResult> hits = new ArrayList<>();
        for (Direction side : Direction.values()) {
            BlockPos neighbour = pos.offset(side);
            BlockState neighbourState = mc.world.getBlockState(neighbour);
            if (neighbourState.isAir() || neighbourState.isReplaceable()) continue;
            // v0.2.36: clicking a chest/door/button/etc. without sneaking
            // uses that block instead of placing - skip such support faces.
            if (!mc.player.isSneaking() && BlockUtils.isClickable(neighbourState.getBlock())) continue;
            Vec3d faceCenter = Vec3d.ofCenter(pos).add(
                side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            double distSq = eye.squaredDistanceTo(faceCenter);
            if (distSq > rangeSq) continue;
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
            // v0.2.36: keep a reach margin to the actual hit point; a face
            // centre inside 4.5 can still have its hit point outside the
            // server's reach check, which silently rejects the placement.
            double effectiveRange = Math.max(1.0, range.get() - 0.2);
            if (eye.squaredDistanceTo(ray.getPos()) > effectiveRange * effectiveRange) continue;
            hits.add(new BlockHitResult(ray.getPos(), side.getOpposite(), neighbour, false));
        }
        hits.sort(Comparator.comparingDouble(h -> eye.squaredDistanceTo(h.getPos())));
        return hits;
    }

    /** Chosen support hit + server aim whose simulated placement matches the schematic. */
    private record AimChoice(BlockHitResult hit, double yaw, double pitch, BlockState simulated) {}

    /**
     * v0.2.38 (Quan 22:32): aim according to the block direction shown in
     * the schematic and place the real block on the server exactly as the
     * schematic shows - same position, type AND direction. The schematic
     * is only the model to look at. For directional blocks every visible
     * support face and several aim points on it are simulated through
     * vanilla {@code getPlacementState} (observer faces along the look
     * direction, piston against it, axis follows the clicked face, ...);
     * only an aim whose simulated facing/horizontal-facing/axis/half
     * equals the schematic state is used. No matching aim from here =
     * do not place it wrong; the player moves and it becomes reachable.
     */
    private AimChoice chooseAim(BlockPos pos, BlockState desired) {
        List<BlockHitResult> hits = visiblePlaceHits(pos);
        if (hits.isEmpty()) return null;
        if (!isDirectional(desired) && !desired.contains(Properties.BLOCK_HALF)) {
            BlockHitResult hit = hits.get(0);
            return new AimChoice(hit, Rotations.getYaw(hit.getPos()), Rotations.getPitch(hit.getPos()), null);
        }
        Vec3d eye = mc.player.getEyePos();
        for (BlockHitResult baseHit : hits) {
            Direction side = baseHit.getSide();
            BlockPos neighbour = baseHit.getBlockPos();
            Vec3d faceCenter = Vec3d.ofCenter(neighbour).add(
                side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            // Tangent axes of this face; aim points across the face change
            // the quantized look direction / half without leaving the face.
            Vec3d[] tangents = switch (side.getAxis()) {
                case X -> new Vec3d[]{new Vec3d(0, 1, 0), new Vec3d(0, 0, 1)};
                case Y -> new Vec3d[]{new Vec3d(1, 0, 0), new Vec3d(0, 0, 1)};
                case Z -> new Vec3d[]{new Vec3d(1, 0, 0), new Vec3d(0, 1, 0)};
            };
            double[] offsets = {0.0, -0.35, 0.35};
            for (double o1 : offsets) {
                for (double o2 : offsets) {
                    Vec3d point = faceCenter
                        .add(tangents[0].multiply(o1))
                        .add(tangents[1].multiply(o2));
                    // The aim ray must really hit this exact face first.
                    Vec3d end = point.add(
                        -side.getOffsetX() * 0.02, -side.getOffsetY() * 0.02, -side.getOffsetZ() * 0.02);
                    BlockHitResult ray = mc.world.raycast(new RaycastContext(
                        eye, end, RaycastContext.ShapeType.OUTLINE,
                        RaycastContext.FluidHandling.NONE, mc.player));
                    if (ray.getType() != HitResult.Type.BLOCK) continue;
                    if (!ray.getBlockPos().equals(neighbour) || ray.getSide() != side) continue;
                    BlockHitResult hit = new BlockHitResult(point, side, neighbour, false);
                    double yaw = Rotations.getYaw(point);
                    double pitch = Rotations.getPitch(point);
                    BlockState simulated = simulatePlacement(desired, hit, yaw, pitch);
                    if (simulated != null && orientationMatches(desired, simulated)) {
                        return new AimChoice(hit, yaw, pitch, simulated);
                    }
                }
            }
        }
        return null;
    }

    private boolean orientationMatches(BlockState desired, BlockState simulated) {
        if (desired.contains(Properties.FACING)
            && (!simulated.contains(Properties.FACING)
                || desired.get(Properties.FACING) != simulated.get(Properties.FACING))) return false;
        if (desired.contains(Properties.HORIZONTAL_FACING)
            && (!simulated.contains(Properties.HORIZONTAL_FACING)
                || desired.get(Properties.HORIZONTAL_FACING) != simulated.get(Properties.HORIZONTAL_FACING))) return false;
        if (desired.contains(Properties.AXIS)
            && (!simulated.contains(Properties.AXIS)
                || desired.get(Properties.AXIS) != simulated.get(Properties.AXIS))) return false;
        return !desired.contains(Properties.BLOCK_HALF)
            || (simulated.contains(Properties.BLOCK_HALF)
                && desired.get(Properties.BLOCK_HALF) == simulated.get(Properties.BLOCK_HALF));
    }

    /** Vanilla placement-state simulation at a candidate aim; rotation restored. */
    private BlockState simulatePlacement(BlockState desired, BlockHitResult hit, double yaw, double pitch) {
        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        float oldHeadYaw = mc.player.getHeadYaw();
        float oldBodyYaw = mc.player.getBodyYaw();
        try {
            mc.player.setYaw((float) yaw);
            mc.player.setHeadYaw((float) yaw);
            mc.player.setBodyYaw((float) yaw);
            mc.player.setPitch((float) pitch);
            ItemPlacementContext context = new ItemPlacementContext(
                mc.player, Hand.MAIN_HAND, new ItemStack(desired.getBlock().asItem()), hit);
            return desired.getBlock().getPlacementState(context);
        } catch (Throwable t) {
            return null;
        } finally {
            mc.player.setYaw(oldYaw);
            mc.player.setHeadYaw(oldHeadYaw);
            mc.player.setBodyYaw(oldBodyYaw);
            mc.player.setPitch(oldPitch);
        }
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
        Item mainHand = mc.player.getMainHandStack().getItem();
        logInfo("[MLP] INFO event=STATUS state={} tick={} playerPos={} schematicInRange={} missingInRange={} candidates={} nextTarget={} placedAttemptsAccepted={} hudRemaining={}/{} wrongState={} selectedSlot={} mainHandItem={} hotbarMissingItem={} range={} delayTicks={} sneaking={} screenOpen={}",
            building ? "BUILDING" : "PREVIEW", tick, playerPos, schematicBlocks, missing,
            candidates, nextTarget, placedCount, hudMissing, hudTotal, hudWrong,
            mc.player.getInventory().getSelectedSlot(), Registries.ITEM.getId(mainHand),
            firstMissingItem, range.get(), delay.get(), mc.player.isSneaking(),
            mc.currentScreen != null);
        if (building && nextTarget == null) {
            String reason = candidates == 0 && missing > 0
                ? "NO_CANDIDATE_WITH_VISIBLE_FACE_IN_RANGE"
                : (firstMissingItem != null ? "ITEM_NOT_IN_HOTBAR" : "NO_PLACEABLE_TARGET");
            logWarn("[MLP] WARN event=BUILDING_BUT_NOT_PLACING reason={} missingInRange={} candidates={} hotbarMissingItem={} hint=move_closer_or_face_the_schematic_and_keep_needed_block_in_hotbar",
                reason, missing, candidates, firstMissingItem);
        }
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
        logWarn("[MLP] WARN event=WARNING message={}", message);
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
