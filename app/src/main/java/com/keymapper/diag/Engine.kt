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
import kotlin.math.hypot

/** Runs in a Shizuku process with shell rights: reads controllers, injects touches. */
class Engine : IEngine.Stub() {
    private class Pointer(val id: Int, var x: Float, var y: Float)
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
    private var camX = 0f
    private var camY = 0f
    private val open = HashSet<String>()
    private val manager = InputManager::class.java.getDeclaredMethod("getInstance").invoke(null)
    private val inject = InputManager::class.java
        .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)

    init {
        thread { while (true) { synchronized(this) { camera() }; Thread.sleep(16) } }
        thread { while (true) { try { scan() } catch (e: Exception) {}; Thread.sleep(5000) } }
    }

    @Synchronized override fun setProfile(profile: String, width: Int, height: Int) {
        pointers.keys.toList().forEach { up(it) }
        camX = 0f
        camY = 0f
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
        map["@cfg"]?.let { size = it.first; speed = it.second }
    }

    override fun destroy() { System.exit(0) }

    private fun scan() {
        val text = Runtime.getRuntime().exec(arrayOf("getevent", "-p"))
            .inputStream.bufferedReader().readText()
        val axis = Regex("([0-9a-f]{4})\\s+: value -?\\d+, min (-?\\d+), max (-?\\d+)")
        for (block in text.split("add device ").drop(1)) {
            val path = Regex("/dev/input/event\\d+").find(block)?.value ?: continue
            val ranges = axis.findAll(block).associate {
                it.groupValues[1].toInt(16) to (it.groupValues[2].toFloat() to it.groupValues[3].toFloat())
            }
            if (!Regex("\\b0130\\b").containsMatchIn(block) ) continue
            synchronized(open) { if (open.add(path)) thread { read(path, ranges) } }
        }
    }

    private fun read(path: String, ranges: Map<Int, Pair<Float, Float>>) {
        val long = android.os.Process.is64Bit()
        val buffer = ByteArray(if (long) 24 else 16)
        val offset = if (long) 16 else 8
        val values = HashMap<Int, Float>()
        // Xbox USB and PlayStation use RX/RY for the right stick; many others use Z/RZ.
        val rxry = 3 in ranges && 4 in ranges
        val rx = if (rxry) 3 else 2
        val ry = if (rxry) 4 else 5
        val l2 = if (rxry) 2 else 10
        val r2 = if (rxry) 5 else 9
        try {
            DataInputStream(FileInputStream(path)).use { input ->
                while (true) {
                    input.readFully(buffer)
                    val b = ByteBuffer.wrap(buffer).order(ByteOrder.nativeOrder())
                    val type = b.getShort(offset).toInt()
                    val code = b.getShort(offset + 2).toInt()
                    val value = b.getInt(offset + 4)
                    synchronized(this) {
                        if (type == 1 && code in 544..547) {
                            values[code] = if (value != 0) 1f else 0f
                            button("B$code", value != 0)
                            stick("DPAD", (values[547] ?: 0f) - (values[546] ?: 0f),
                                (values[545] ?: 0f) - (values[544] ?: 0f))
                        } else if (type == 1) button("B$code", value != 0)
                        if (type == 3) {
                            val (min, max) = ranges[code] ?: (-1f to 1f)
                            val span = if (max > min) max - min else 1f
                            values[code] = (value - min) / span * 2 - 1
                            when (code) {
                                0, 1 -> stick("LS", values[0] ?: 0f, values[1] ?: 0f)
                                rx, ry -> stick("RS", values[rx] ?: 0f, values[ry] ?: 0f)
                                16, 17 -> {
                                    val h = values[16] ?: 0f
                                    val v = values[17] ?: 0f
                                    stick("DPAD", h, v)
                                    button("B546", h < -0.5f)
                                    button("B547", h > 0.5f)
                                    button("B544", v < -0.5f)
                                    button("B545", v > 0.5f)
                                }
                                l2 -> button("B312", values[code]!! > 0f)
                                r2 -> button("B313", values[code]!! > 0f)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(this) { camX = 0f; camY = 0f; generation++; held.clear(); pointers.keys.toList().forEach { up(it) } }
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

    private fun stick(name: String, x: Float, y: Float) {
        val p = map[name] ?: return
        if (name == "RS" && speed > 0f) { camX = x; camY = y; return }
        val length = hypot(x, y)
        if (length < 0.25f) return up(name)
        val cx = p.first * width
        val cy = p.second * height
        val radius = height * size / maxOf(length, 1f)
        if (name !in pointers) down(name, cx, cy)
        down(name, cx + x * radius, cy + y * radius)
    }

    /** Right stick as camera: swipe from the anchor, lift and repeat at the edge. */
    private fun camera() {
        val p = map["RS"] ?: return
        if (speed <= 0f) return
        if (hypot(camX, camY) < 0.2f) return up("RS")
        val cx = p.first * width
        val cy = p.second * height
        val now = pointers["RS"] ?: return down("RS", cx, cy)
        val boost = minOf(hypot(camX, camY), 1f)
        val x = now.x + camX * boost * speed * height * 0.012f
        val y = now.y + camY * boost * speed * height * 0.012f
        if (hypot(x - cx, y - cy) > height * 0.25f) up("RS") else down("RS", x, y)
    }

    private fun down(name: String, x: Float, y: Float) {
        val old = pointers[name]
        if (old != null) {
            old.x = x
            old.y = y
            send(MotionEvent.ACTION_MOVE)
            return
        }
        val id = (0..9).firstOrNull { i -> pointers.values.none { it.id == i } } ?: return
        if (pointers.isEmpty()) downTime = SystemClock.uptimeMillis()
        pointers[name] = Pointer(id, x, y)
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
        try { inject.invoke(manager, event, 0) } catch (e: Exception) {}
        event.recycle()
    }
}
