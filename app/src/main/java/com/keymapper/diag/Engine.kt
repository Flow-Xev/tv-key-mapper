package com.keymapper.diag

import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.DataInputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/** Runs in a Shizuku process with shell rights: reads controllers, injects touches. */
class Engine : IEngine.Stub() {
    private class Pointer(val id: Int, var x: Float, var y: Float)

    /**
     * The center is always the middle of the declared range. The value reported at scan time is
     * NOT a safe center: before the first input it is often 0, which on a 0..255 pad means
     * "full up-left", leaving sticks stuck down-right and triggers stuck pressed.
     * Small drift is handled by the radial deadzone.
     */
    private class Axis(val min: Float, val max: Float, val initial: Float) {
        fun normalize(raw: Float): Float {
            if (max <= min) return 0f
            return ((raw - (min + max) / 2f) / ((max - min) / 2f)).coerceIn(-1f, 1f)
        }
        fun atMin() = initial <= min + (max - min) * 0.05f
        fun nearMiddle() = abs(normalize(initial)) < 0.25f
    }

    private val pointers = LinkedHashMap<String, Pointer>()
    private var map = mapOf<String, Pair<Float, Float>>()
    private var width = 1920
    private var height = 1080
    private var downTime = 0L
    private var modes = mapOf<String, Int>()
    private val held = HashSet<String>()
    private var generation = 0
    private var size = 0.12f
    private var speed = 1f
    private var deadzone = 0.2f
    private var curve = 1.6f
    private var camX = 0f
    private var camY = 0f
    // Virtual offset from the RS anchor, accumulated over time rather than per-tick, plus the
    // wall-clock time of the last tick. Keeping the offset continuous (instead of reading it back
    // off wherever the last injected touch landed) is what makes direction changes and resets
    // behave consistently regardless of how long each tick actually took.
    private var camOffX = 0f
    private var camOffY = 0f
    private var camLastTick = 0L
    private val open = HashSet<String>()
    private val manager = InputManager::class.java.getDeclaredMethod("getInstance").invoke(null)
    private val inject = InputManager::class.java
        .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)

    private val devices = LinkedHashMap<String, String>()
    private var events = 0L
    private var sent = 0
    private var failed = 0
    private var error = "none"
    private var profileKeys = "none"
    private var lastSticks = "none"

    @Synchronized override fun status(): String =
        "Controllers: ${devices.values.joinToString().ifEmpty { "NONE FOUND" }}\n" +
            "Input events: $events\nLast sticks: $lastSticks\nLast layout: $profileKeys\n" +
            "Touches sent: $sent, failed: $failed\nError: $error"

    init {
        thread { while (true) { synchronized(this) { camera() }; Thread.sleep(16) } }
        thread { while (true) { try { scan() } catch (e: Exception) { error = "scan: $e" }; Thread.sleep(2000) } }
    }

    @Synchronized override fun setProfile(profile: String, width: Int, height: Int) {
        pointers.keys.toList().forEach { up(it) }
        camX = 0f
        camY = 0f
        camOffX = 0f
        camOffY = 0f
        generation++
        modes = profile.split(";").filter { it.isNotEmpty() && !it.startsWith("@") }
            .associate { it.substringBefore(":") to (it.split(",").getOrNull(2)?.toInt() ?: 0) }
        this.width = width
        this.height = height
        map = profile.split(";").filter { it.isNotEmpty() }.associate {
            val (name, pos) = it.split(":")
            val (x, y) = pos.split(",")
            name to (x.toFloat() to y.toFloat())
        }
        if (map.isNotEmpty()) profileKeys = map.keys.filter { !it.startsWith("@") }.joinToString()
        map["@cfg"]?.let { size = it.first; speed = it.second }
        map["@dz"]?.let {
            deadzone = it.first.coerceIn(0.05f, 0.6f)
            curve = it.second.coerceIn(1f, 3f)
        }
    }

    override fun destroy() { System.exit(0) }

    private fun scan() {
        val text = Runtime.getRuntime().exec(arrayOf("getevent", "-p"))
            .inputStream.bufferedReader().readText()
        val axis = Regex("([0-9a-f]{4})\\s+: value (-?\\d+), min (-?\\d+), max (-?\\d+)(?:, fuzz (-?\\d+))?(?:, flat (-?\\d+))?")
        for (block in text.split("add device ").drop(1)) {
            val path = Regex("/dev/input/event\\d+").find(block)?.value ?: continue
            val ranges = HashMap<Int, Axis>()
            for (m in axis.findAll(block)) {
                val code = m.groupValues[1].toInt(16)
                val value = m.groupValues[2].toFloat()
                val min = m.groupValues[3].toFloat()
                val max = m.groupValues[4].toFloat()
                val a = Axis(min, max, value)
                ranges[code] = a
            }
            if (!Regex("\\b0130\\b").containsMatchIn(block)) continue
            synchronized(open) { if (open.add(path)) thread { read(path, ranges) } }
        }
    }

    private fun read(path: String, ranges: Map<Int, Axis>) {
        val long = android.os.Process.is64Bit()
        val buffer = ByteArray(if (long) 24 else 16)
        val offset = if (long) 16 else 8
        val values = HashMap<Int, Float>()
        // Xbox USB and PlayStation use RX/RY for the right stick; many others use Z/RZ.
        // Pads with GAS/BRAKE triggers, or with triggers resting on RX/RY, use Z/RZ instead.
        val rxry = 3 in ranges && 4 in ranges && 9 !in ranges && 10 !in ranges &&
            !(ranges[3]!!.atMin() && ranges[4]!!.atMin() &&
                ranges[2]?.nearMiddle() == true && ranges[5]?.nearMiddle() == true)
        // Sticks are applied once per input report, so X and Y always change together.
        val changed = LinkedHashSet<String>()
        val rx = if (rxry) 3 else 2
        val ry = if (rxry) 4 else 5
        val l2 = if (rxry) 2 else 10
        val r2 = if (rxry) 5 else 9
        synchronized(this) {
            devices[path] = "${path.substringAfterLast('/')} right=$rx,$ry axes=${ranges.keys.sorted()}"
        }
        try {
            DataInputStream(FileInputStream(path)).use { input ->
                while (true) {
                    input.readFully(buffer)
                    val b = ByteBuffer.wrap(buffer).order(ByteOrder.nativeOrder())
                    val type = b.getShort(offset).toInt()
                    val code = b.getShort(offset + 2).toInt()
                    val value = b.getInt(offset + 4)
                    synchronized(this) {
                        if (type == 1 || type == 3) events++
                        if (type == 0 && code == 0) {
                            changed.forEach {
                                when (it) {
                                    "LS" -> stick(it, values[0] ?: 0f, values[1] ?: 0f)
                                    "RS" -> stick(it, values[rx] ?: 0f, values[ry] ?: 0f)
                                    else -> stick(it, values[16] ?: 0f, values[17] ?: 0f)
                                }
                            }
                            changed.clear()
                            lastSticks = "L %.1f,%.1f  R %.1f,%.1f".format(
                                values[0] ?: 0f, values[1] ?: 0f, values[rx] ?: 0f, values[ry] ?: 0f)
                        }
                        if (type == 1 && code in 544..547) {
                            values[code] = if (value != 0) 1f else 0f
                            button("B$code", value != 0)
                            stick("DPAD", (values[547] ?: 0f) - (values[546] ?: 0f),
                                (values[545] ?: 0f) - (values[544] ?: 0f))
                        } else if (type == 1) button("B$code", value != 0)
                        if (type == 3) {
                            val a = ranges[code]
                            val norm = a?.normalize(value.toFloat()) ?: value.toFloat().coerceIn(-1f, 1f)
                            values[code] = norm
                            when (code) {
                                0, 1 -> changed.add("LS")
                                rx, ry -> changed.add("RS")
                                16, 17 -> {
                                    val h = values[16] ?: 0f
                                    val v = values[17] ?: 0f
                                    changed.add("DPAD")
                                    button("B546", h < -0.5f)
                                    button("B547", h > 0.5f)
                                    button("B544", v < -0.5f)
                                    button("B545", v > 0.5f)
                                }
                                l2 -> button("B312", values[code]!! > -0.5f)
                                r2 -> button("B313", values[code]!! > -0.5f)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(this) {
                error = "read: $e"
                devices.remove(path)
                camX = 0f; camY = 0f; camOffX = 0f; camOffY = 0f
                generation++; held.clear(); pointers.keys.toList().forEach { up(it) }
            }
            synchronized(open) { open.remove(path) }
        }
    }

    private fun button(name: String, pressed: Boolean) {
        // Act only on changes; analog triggers report many times per press.
        if (pressed) { if (!held.add(name)) return } else if (!held.remove(name)) return
        val p = map[name] ?: return
        val x = p.first * width
        val y = p.second * height
        val far = height * 0.2f
        val mode = modes[name] ?: 0
        if (mode == 0) {
            if (pressed) down(name, x, y) else up(name)
            return
        }
        if (!pressed) return
        when (mode) {
            1 -> gesture(name, x, y, 0f, 0f, 1)
            2 -> if (name in pointers) up(name) else down(name, x, y)
            3 -> gesture(name, x, y, 0f, 0f, 2)
            4 -> gesture(name, x, y, 0f, -far, 1)
            5 -> gesture(name, x, y, 0f, far, 1)
            6 -> gesture(name, x, y, -far, 0f, 1)
            7 -> gesture(name, x, y, far, 0f, 1)
        }
    }

    private fun gesture(name: String, x: Float, y: Float, dx: Float, dy: Float, times: Int) {
        if (name in pointers) return
        val run = generation
        down(name, x, y)
        thread {
            fun step(action: () -> Unit) { synchronized(this) { if (run == generation) action() } }
            for (t in 1..times) {
                if (t > 1) { Thread.sleep(60); step { down(name, x, y) } }
                for (i in 1..6) {
                    Thread.sleep(10)
                    if (dx != 0f || dy != 0f) step { down(name, x + dx * i / 6, y + dy * i / 6) }
                }
                step { up(name) }
            }
        }
    }

    /**
     * Maps a raw stick vector to a touch position around the stick's screen anchor.
     *
     * The previous version snapped straight to a fixed radius the instant the deadzone was
     * cleared, so any push past the deadzone looked the same as full deflection ("moves way
     * more than intended"), while anything under the deadzone did nothing at all and the finger
     * visually "stuck" at the anchor until the push was big enough. This version:
     *  - applies a radial (not per-axis) deadzone, then rescales the remaining range back to
     *    0..1 so the first movement past the deadzone starts small instead of jumping to max,
     *  - applies a response curve so small pushes give fine control and large pushes still
     *    reach the full radius,
     *  - scales the touch radius by how far the stick is actually pushed, instead of always
     *    jumping to the max radius, so partial pushes look and feel proportional.
     */
    private fun stick(name: String, x: Float, y: Float) {
        val p = map[name] ?: return
        if (name == "RS" && speed > 0f) { camX = x; camY = y; return }
        val length = hypot(x, y)
        if (length < deadzone) return up(name)
        val cx = p.first * width
        val cy = p.second * height
        // Rescale so just-past-deadzone starts at ~0 travel and full deflection reaches 1.
        val usable = ((length - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        // Response curve: eases fine aiming near center, still reaches full radius at the edge.
        val eased = usable.toDouble().pow(curve.toDouble()).toFloat()
        val radius = height * size * eased
        // Keep direction from the raw vector, magnitude from the eased value.
        val nx = x / length
        val ny = y / length
        if (name !in pointers) down(name, cx, cy)
        down(name, cx + nx * radius, cy + ny * radius)
    }

    /**
     * Right stick as camera: a continuous swipe from the anchor. We keep our own virtual offset
     * (camOffX/camOffY) instead of deriving the next point from wherever the last touch happened
     * to land — that was the source of the "moves more sometimes, nothing sometimes, wrong
     * direction sometimes" bugs:
     *  - Movement is scaled by real elapsed time, not a fixed per-tick amount, so a delayed or
     *    bunched-up tick (e.g. under lock contention from a busy controller) no longer produces
     *    a bigger or smaller step than intended — the result is the same regardless of jitter in
     *    when the tick actually ran.
     *  - The offset accumulates every tick, even sub-pixel amounts, so a light touch is never
     *    silently dropped by the anti-jitter rounding in down() — only the on-screen RENDER point
     *    (anchor + offset, rounded) is subject to that, not the underlying math.
     *  - Reversing the stick immediately reverses the offset's direction, because the offset is
     *    the single source of truth for "where the camera has swiped to" — it doesn't need to
     *    travel back through a stale touch point first.
     *  - On hitting the edge of the travel circle we lift, reset the offset to zero and redown at
     *    the anchor — so every swipe is the same length and the reset is in the *same* coordinate
     *    space the offset is tracked in, instead of snapping back to a recomputed anchor point.
     */
    private fun camera() {
        val p = map["RS"] ?: return
        val now = SystemClock.uptimeMillis()
        val dt = if (camLastTick == 0L) 16L else (now - camLastTick).coerceIn(1L, 100L)
        camLastTick = now
        if (speed <= 0f) return
        val length = hypot(camX, camY)
        if (length < deadzone) {
            // Stick centered: lift and reset so the next push starts a fresh swipe from the anchor.
            up("RS")
            camOffX = 0f
            camOffY = 0f
            return
        }
        val cx = p.first * width
        val cy = p.second * height
        // Touch down first and start dragging on the next tick, so the game sees a clean swipe.
        if ("RS" !in pointers) return down("RS", cx, cy)
        val usable = ((length - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val eased = usable.toDouble().pow(curve.toDouble()).toFloat()
        val nx = camX / length
        val ny = camY / length
        // Pixels per second at full deflection, scaled by the chosen camera speed; dt makes this
        // frame-rate independent so a slow tick still moves the same total distance as two fast ones.
        val pixelsPerSecond = speed * height * 1.2f
        camOffX += nx * eased * pixelsPerSecond * (dt / 1000f)
        camOffY += ny * eased * pixelsPerSecond * (dt / 1000f)
        val maxRadius = height * 0.38f
        val offLength = hypot(camOffX, camOffY)
        if (offLength > maxRadius) {
            // Reached the edge of the travel circle: lift, reset the virtual offset to zero and
            // redown at the anchor on the very next tick, so the swipe restarts clean instead of
            // snapping to an intermediate point.
            up("RS")
            camOffX = 0f
            camOffY = 0f
            return
        }
        val x = (cx + camOffX).coerceIn(0f, width - 1f)
        val y = (cy + camOffY).coerceIn(0f, height - 1f)
        down("RS", x, y)
    }

    private fun down(name: String, x: Float, y: Float) {
        // Last line of defense: never inject a coordinate outside the real screen, whatever
        // anchor, gesture offset or stick math produced it — off-screen touches are ignored or
        // mishandled by many apps and can look exactly like a stuck or dead input.
        val cx = x.coerceIn(0f, width - 1f)
        val cy = y.coerceIn(0f, height - 1f)
        val old = pointers[name]
        if (old != null) {
            // Ignore sub-pixel noise so we don't flood the system with ACTION_MOVE events for
            // movement too small to see — this is part of what made sticks feel "jittery/stuck".
            if (abs(old.x - cx) < 0.5f && abs(old.y - cy) < 0.5f) return
            old.x = cx
            old.y = cy
            send(MotionEvent.ACTION_MOVE)
            return
        }
        val id = (0..9).firstOrNull { i -> pointers.values.none { it.id == i } } ?: return
        if (pointers.isEmpty()) downTime = SystemClock.uptimeMillis()
        pointers[name] = Pointer(id, cx, cy)
        send(if (pointers.size == 1) MotionEvent.ACTION_DOWN
        else MotionEvent.ACTION_POINTER_DOWN or ((pointers.size - 1) shl 8))
    }

    private fun up(name: String) {
        val index = pointers.keys.indexOf(name)
        if (index < 0) return
        send(if (pointers.size == 1) MotionEvent.ACTION_UP
        else MotionEvent.ACTION_POINTER_UP or (index shl 8))
        pointers.remove(name)
    }

    private fun send(action: Int) {
        val list = pointers.values.toList()
        val props = Array(list.size) { i ->
            MotionEvent.PointerProperties().apply { id = list[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(list.size) { i ->
            MotionEvent.PointerCoords().apply { x = list[i].x; y = list[i].y; pressure = 1f; size = 1f }
        }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, list.size,
            props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            if (inject.invoke(manager, event, 0) == true) sent++ else failed++
        } catch (e: Exception) { failed++; error = "touch: ${e.cause ?: e}" }
        event.recycle()
    }
}
