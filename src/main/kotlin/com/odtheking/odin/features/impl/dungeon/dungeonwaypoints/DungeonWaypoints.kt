package com.odtheking.odin.features.impl.dungeon.dungeonwaypoints

import com.github.stivais.commodore.parsers.CommandParsable
import com.mojang.blaze3d.platform.InputConstants
import com.odtheking.odin.OdinMod.scope
import com.odtheking.odin.clickgui.settings.RenderableSetting.Companion.withDependency
import com.odtheking.odin.clickgui.settings.impl.*
import com.odtheking.odin.clickgui.settings.impl.KeybindSetting.Companion.isDown
import com.odtheking.odin.events.*
import com.odtheking.odin.events.core.EventPriority
import com.odtheking.odin.events.core.on
import com.odtheking.odin.events.core.onReceive
import com.odtheking.odin.features.Module
import com.odtheking.odin.features.impl.render.Etherwarp
import com.odtheking.odin.utils.Color
import com.odtheking.odin.utils.Colors
import com.odtheking.odin.utils.isEtherwarpItem
import com.odtheking.odin.utils.itemId
import com.odtheking.odin.utils.modMessage
import com.odtheking.odin.utils.skyblock.dungeon.DungeonUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

/**
 * Custom Waypoints for Dungeons
 * @author Bonsai
 */
object DungeonWaypoints : Module(
    name = "Dungeon Waypoints",
    description = "Custom Waypoints for Dungeon Rooms."
) {
    var allowEdits by BooleanSetting("Allow Edits", false, desc = "Allows you to edit waypoints.")
    val allowTextEdit by BooleanSetting("Allow Text Edit", false, desc = "Allows you to set the text of a waypoint while sneaking.").withDependency { allowEdits }

    val titleScale by NumberSetting("Title Scale", 1f, 0.1..4.0, increment = 0.1f, desc = "The scale of the titles of waypoints.")
    val disableDepth by BooleanSetting("Global Depth", false, desc = "Disables depth testing for all waypoints.")

    private val editorHud by HUD("Editor HUD", "Shows information about the waypoint you're placing or looking at.", false, example = { drawWaypointEditorExample() }) {
        drawWaypointEditorHud()
    }

    private val settingsDropDown by DropdownSetting("Next Waypoint Settings", desc = "Shows settings for the next waypoint you place.")
    var waypointType by SelectorSetting("Waypoint Type", WaypointType.NONE, desc = "The type of waypoint you want to place.").withDependency { settingsDropDown }
    var color by ColorSetting("Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the next waypoint you place.").withDependency { settingsDropDown }
    var filled by BooleanSetting("Filled", false, desc = "If the next waypoint you place should be 'filled'.").withDependency { settingsDropDown }
    var depthCheck by BooleanSetting("Depth check", false, desc = "Whether the next waypoint you place should have a depth check.").withDependency { settingsDropDown }
    var useBlockSize by BooleanSetting("Use block size", true, desc = "Use the size of the block you click for waypoint size.").withDependency { settingsDropDown }
    var sizeX by NumberSetting("Size X", 1.0, .1..5.0, 0.01, desc = "The X size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }
    var sizeY by NumberSetting("Size Y", 1.0, .1..5.0, 0.01, desc = "The Y size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }
    var sizeZ by NumberSetting("Size Z", 1.0, .1..5.0, 0.01, desc = "The Z size of the next waypoint you place.").withDependency { !useBlockSize && settingsDropDown }

    private val editModeSettings by DropdownSetting("Edit Mode Settings", desc = "Shows color settings for the cyclable edit-mode presets.")
    private var presetNone by ColorSetting("None Color", Colors.MINECRAFT_GREEN, true, "Color for \"None\" Waypoints").withDependency { editModeSettings }
    private var presetNormal by ColorSetting("Normal Color", Colors.MINECRAFT_RED, true, "Color for Normal Waypoints").withDependency { editModeSettings }
    private var presetSecret by ColorSetting("Secret Color", Colors.MINECRAFT_BLUE, true, "Color for cyclable preset 3.").withDependency { editModeSettings }
    private var presetEtherwarp by ColorSetting("Etherwarp Color", Colors.MINECRAFT_GOLD, true, "Color for cyclable preset 4.").withDependency { editModeSettings }
    private var cycleWaypointType by KeybindSetting("Cycle Waypoint", InputConstants.UNKNOWN, "Keybind to cycle the waypoint type.").withDependency { editModeSettings }
        .onPress {
            if (!allowEdits) return@onPress
            waypointType = WaypointType.entries[(waypointType.ordinal + 1) % WaypointType.entries.size]
            color = when (waypointType) {
                WaypointType.NONE -> presetNone
                WaypointType.NORMAL -> presetNormal
                WaypointType.SECRET -> presetSecret
                WaypointType.ETHERWARP -> presetEtherwarp
            }
            config?.save()
            modMessage("§aWaypoint type changed to §c${waypointType.label}§a.")
        }

    private val triggerDropdown by DropdownSetting("Etherwarp Trigger Settings", desc = "Shows settings for the etherwarp trigger.")
    private val etherTrigger by BooleanSetting("Etherwarp Trigger", false, desc = "Etherwarps when you aim at a waypoint while sneaking.").withDependency { triggerDropdown }
    private val triggerAllTypes by BooleanSetting("All Waypoint Types", true, desc = "Triggers on every waypoint instead of only etherwarp ones.").withDependency { triggerDropdown && etherTrigger }
    private val triggerNeedsKey by BooleanSetting("Require Key", false, desc = "Only triggers while the trigger key is held.").withDependency { triggerDropdown && etherTrigger }
    private val triggerKey by KeybindSetting("Trigger Key", InputConstants.UNKNOWN, "Key to hold for the etherwarp trigger.").withDependency { triggerDropdown && etherTrigger && triggerNeedsKey }
    private val triggerTicks by NumberSetting("Ticks On Target", 1, 1..10, desc = "How many ticks you need to aim at the waypoint before it triggers.", unit = "t").withDependency { triggerDropdown && etherTrigger }
    private val triggerRetry by NumberSetting("Retry Delay", 500, 250..1500, 50, desc = "How long to wait for the server before trying again. Keep this above your ping.", unit = "ms").withDependency { triggerDropdown && etherTrigger }

    var selectedPackIds by ListSetting("Selected Waypoint Packs", mutableListOf<String>())
    var editPackId by StringSetting("Edit Waypoint Pack", "", length = 256, desc = "", placeholder = "").hide()
    var loadedPacks: MutableMap<String, MutableMap<String, MutableList<DungeonWaypoint>>> = mutableMapOf()
    var allActiveWaypoints: MutableMap<String, MutableList<DungeonWaypoint>> = mutableMapOf()

    private val resetButton by ActionSetting("Reset Current Room", desc = "Resets the waypoints for the current room.") {
        val room = DungeonUtils.currentRoom ?: return@ActionSetting modMessage("§cRoom not found!")
        val waypoints = getEditableWaypoints(room)
        if (waypoints.isEmpty()) return@ActionSetting modMessage("§cCurrent room does not have any editable waypoints!")
        waypoints.clear()
        syncRoomToActive(room)
        scope.launch { saveWaypoints() }
        modMessage("§aSuccessfully reset current room!")
    }

    var lastEtherPos: BlockPos? = null
    var lastEtherTime = 0L

    private var packsLoaded = false

    private var triggerTarget: BlockPos? = null
    private var ticksOnTarget = 0
    private val usedTargets: MutableSet<BlockPos> = ConcurrentHashMap.newKeySet()
    @Volatile
    private var triggerBlockedUntil = 0L

    init {
        onReceive<ClientboundPlayerPositionPacket> {
            // Has to run first, onEtherwarp clears lastEtherPos.
            lastEtherPos?.let { pos ->
                if (System.currentTimeMillis() - lastEtherTime <= 1000 && change.position.distanceTo(Vec3(pos)) <= 3) usedTargets.add(pos)
            }
            SecretWaypoints.onEtherwarp(this)
            // Give the client time to apply the new position before aiming from it.
            triggerBlockedUntil = System.currentTimeMillis() + 100L
        }

        on<TickEvent.End> {
            tickEtherTrigger()
        }

        on<SecretPickupEvent.Bat> {
            SecretWaypoints.onSecret(this)
        }

        on<SecretPickupEvent.Item> {
            SecretWaypoints.onSecret(this)
        }

        on<SecretPickupEvent.Interact> {
            SecretWaypoints.onSecret(this)
        }

        on<RoomEnterEvent> {
            room?.setWaypoints()
        }

        on<LevelEvent.Load> {
            if (!packsLoaded) {
                packsLoaded = true
                scope.launch(Dispatchers.IO) { loadWaypoints() }
            }
            resetClickedWaypoints()
            lastEtherPos = null
            lastEtherTime = 0L
            resetTriggerTarget()
            usedTargets.clear()
            triggerBlockedUntil = 0L
        }

        on<RenderExtractEvent> (EventPriority.HIGHEST) {
            renderWaypoints(this)
        }

        on<InputEvent> {
            handleEditorInput(this)
        }
    }

    private fun resetTriggerTarget() {
        triggerTarget = null
        ticksOnTarget = 0
    }

    private fun tickEtherTrigger() {
        val target = findTriggerTarget() ?: return resetTriggerTarget()

        if (target != triggerTarget) {
            triggerTarget = target
            ticksOnTarget = 0
        }
        if (++ticksOnTarget < triggerTicks) return

        val player = mc.player ?: return
        val now = System.currentTimeMillis()
        lastEtherPos = target
        lastEtherTime = now
        triggerBlockedUntil = now + triggerRetry
        resetTriggerTarget()
        // Sent right away instead of queueing a click, so the aim can't move off the block first.
        mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    private fun findTriggerTarget(): BlockPos? {
        if (!etherTrigger || allowEdits || !DungeonUtils.inClear || mc.gui.screen() != null) return null
        if (triggerNeedsKey && !triggerKey.isDown()) return null
        if (System.currentTimeMillis() < triggerBlockedUntil) return null

        val player = mc.player ?: return null
        val item = player.mainHandItem.isEtherwarpItem() ?: return null
        val sneaking = player.lastSentInput.shift()
        if (!sneaking && item.itemId != "ETHERWARP_CONDUIT") return null

        val room = DungeonUtils.currentRoom ?: return null
        if (room.waypoints.none(::canTrigger)) return null

        val etherPos = Etherwarp.getEtherPos(player.position(), Etherwarp.getEtherwarpDistance(item), etherWarp = true, sneaking = sneaking)
        val pos = etherPos.pos?.takeIf { etherPos.succeeded } ?: return null
        return pos.takeIf { room.waypoints.any { wp -> wp.blockPos == pos && canTrigger(wp) } }
    }

    private fun canTrigger(waypoint: DungeonWaypoint): Boolean =
        !waypoint.isClicked && waypoint.blockPos !in usedTargets && (triggerAllTypes || waypoint.type == WaypointType.ETHERWARP)

    @CommandParsable
    enum class WaypointType {
        NONE, NORMAL, SECRET, ETHERWARP
    }

    data class DungeonWaypoint(
        val blockPos: BlockPos, val color: Color, val filled: Boolean,
        val depth: Boolean, val aabb: AABB, val title: String? = null,
        var type: WaypointType? = null, @Transient var isClicked: Boolean = false,
    ) {
        inline val isSecret: Boolean get() = type == WaypointType.SECRET
    }

    override fun onKeybind() {
        allowEdits = !allowEdits
        config?.save()
        modMessage("Dungeon Waypoint editing ${if (allowEdits) "§aenabled" else "§cdisabled"}§r!")
    }
}
