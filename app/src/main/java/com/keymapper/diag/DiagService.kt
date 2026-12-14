package com.keymapper.diag

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.*
import android.os.IBinder
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import rikka.shizuku.Shizuku

class DiagService : AccessibilityService() {
    companion object { var instance: DiagService? = null }

    private var engine: IEngine? = null
    private var binding = false
    private var game = ""
    private var paused = false
    private var editor: View? = null
    private var menu: View? = null
    private var choice = 0
    // name:x,y,type as screen fractions. Starting points only; game layouts differ.
    private val presets = listOf(
        "LS:0.16,0.72,0;RS:0.66,0.45,0;B313:0.85,0.68,0;B312:0.93,0.47,1;B304:0.93,0.72,1;" +
            "B305:0.84,0.88,1;B307:0.75,0.87,1;B308:0.66,0.87,1;B310:0.44,0.88,1;B311:0.57,0.88,1",
        "B546:0.09,0.80,0;B547:0.23,0.80,0;B313:0.90,0.74,0;B312:0.76,0.82,0;B304:0.90,0.52,0",
        "LS:0.16,0.73,0;B304:0.88,0.80,0;B305:0.94,0.66,0;B307:0.79,0.71,0;B308:0.86,0.55,0")
    private val cfg by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var items = LinkedHashMap<String, Pair<Float, Float>>()
    private var selected = "LS"
    private var row = 0
    private var moving = false
    private val modes = HashMap<String, Int>()
    private val types = listOf("Hold", "Tap once", "Toggle", "Double tap",
        "Swipe up", "Swipe down", "Swipe left", "Swipe right")
    private val prefs by lazy { getSharedPreferences("profiles", MODE_PRIVATE) }
    private val windows by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val fixed = listOf("LS", "RS", "DPAD", "B304", "B305", "B307", "B308",
        "B310", "B311", "B312", "B313", "B314", "B315", "B544", "B545", "B546", "B547")

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            engine = IEngine.Stub.asInterface(b)
            binding = false
            apply()
        }
        override fun onServiceDisconnected(n: ComponentName?) { engine = null; binding = false }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var mover: Runnable? = null
    val connected get() = engine != null
    fun status(): String = try { engine?.status() ?: "Engine NOT connected. Check Shizuku." }
        catch (e: Exception) { "Engine error: $e" }
    private val received = Shizuku.OnBinderReceivedListener { connect() }
    private val dead = Shizuku.OnBinderDeadListener { engine = null; binding = false }
    private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> connect() }

    fun connect() {
        if (engine != null || binding || !Shizuku.pingBinder() ||
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return
        binding = true
        val args = Shizuku.UserServiceArgs(ComponentName(packageName, Engine::class.java.name))
            .daemon(false).processNameSuffix("engine").version(17)
        try { Shizuku.bindUserService(args, connection) }
        catch (e: Exception) { binding = false; toast("Shizuku error: ${e.message}") }
        handler.postDelayed({ if (engine == null) binding = false }, 10000)
    }

    override fun onServiceConnected() {
        instance = this
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        connect()
    }
    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(dead)
        Shizuku.removeRequestPermissionResultListener(permission)
        instance = null
        send("")
        super.onDestroy()
    }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        connect()
        if (editor != null) return
        val name = event?.packageName?.toString() ?: return
        val home = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val next = when {
            name == home -> ""
            name == packageName ->
                if (event.className?.toString()?.endsWith("MainActivity") == true) "" else return
            packageManager.getLaunchIntentForPackage(name) != null ||
                packageManager.getLeanbackLaunchIntentForPackage(name) != null -> name
            else -> return
        }
        if (next != game) { game = next; apply() }
    }

    private fun send(profile: String) {
        val size = Point()
        windows.defaultDisplay.getRealSize(size)
        try { engine?.setProfile(profile, size.x, size.y) } catch (e: Exception) { engine = null }
    }

    fun apply() {
        val profile = prefs.getString(game, "") ?: ""
        send(if (paused || editor != null || menu != null || profile.isEmpty()) ""
            else "$profile;@cfg:${cfg.getFloat("size", 0.12f)},${cfg.getFloat("speed", 1f)}" +
                ";@dz:${cfg.getFloat("deadzone", 0.2f)},${cfg.getFloat("curve", 1.6f)}")
    }

    private fun overlay(view: View, w: Int, h: Int, place: Int) {
        windows.addView(view, WindowManager.LayoutParams(w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = place })
    }

    private fun options() = listOf("Edit mappings", "Auto layout: shooter", "Auto layout: racing",
        "Auto layout: action", if (paused) "Resume mapping" else "Pause mapping",
        "Close")

    private fun openMenu() {
        choice = 0
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f }
        val view = object : View(this) {
            override fun onDraw(c: Canvas) {
                c.drawColor(0xEE17181C.toInt())
                options().forEachIndexed { i, s ->
                    paint.color = if (i == choice) Color.WHITE else 0x00000000
                    c.drawRoundRect(20f, 20f + i * 80, width - 20f, 90f + i * 80, 16f, 16f, paint)
                    paint.color = if (i == choice) Color.BLACK else Color.WHITE
                    c.drawText(s, 50f, 66f + i * 80, paint)
                }
            }
        }
        overlay(view, 520, 500, Gravity.CENTER)
        menu = view
        apply()
    }

    private fun closeMenu() {
        menu?.let { windows.removeView(it) }
        menu = null
        apply()
    }

    private fun menuKey(code: Int): Boolean {
        val count = options().size
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> choice = (choice + count - 1) % count
            KeyEvent.KEYCODE_DPAD_DOWN -> choice = (choice + 1) % count
            KeyEvent.KEYCODE_BACK -> closeMenu()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                val picked = choice
                if (picked == 4) paused = !paused
                closeMenu()
                val fresh = game.startsWith("com.dts.freefire") && !prefs.contains(game)
                if (picked == 0) openEditor(if (fresh) presets[0] else null)
                if (picked in 1..3) openEditor(presets[picked - 1])
            }
            else -> return false
        }
        menu?.invalidate()
        return true
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        if (e.keyCode == cfg.getInt("shortcut", KeyEvent.KEYCODE_MENU)) {
            if (!down) {
                if (e.eventTime - e.downTime > 800) {
                    paused = !paused
                    apply()
                    toast(if (paused) "Mapping paused" else "Mapping resumed")
                } else if (editor != null) closeEditor(true)
                else if (menu != null) closeMenu()
                else openMenu()
            }
            return true
        }
        if (menu != null) {
            val ours = e.keyCode in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_BUTTON_A)
            if (ours && !down) menuKey(e.keyCode)
            return ours
        }
        if (editor == null) return false
        val up = e.keyCode == KeyEvent.KEYCODE_DPAD_UP
        val downKey = e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        val left = e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        val right = e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER
        val back = e.keyCode == KeyEvent.KEYCODE_BACK
        when {
            KeyEvent.isGamepadButton(e.keyCode) && e.scanCode > 0 -> if (first) {
                selected = "B${e.scanCode}"
                items.getOrPut(selected) { 0.5f to 0.5f }
                row = rows().indexOf(selected)
                moving = true
            }
            !(up || downKey || left || right || ok || back) -> return false
            moving -> {
                if (first && left) hold(-1f, 0f)
                if (first && right) hold(1f, 0f)
                if (first && up) hold(0f, -1f)
                if (first && downKey) hold(0f, 1f)
                if (!down) release()
                if (!down && (ok || back)) moving = false
            }
            first && (up || downKey) -> {
                val all = rows()
                row = (row + (if (up) all.size - 1 else 1)) % all.size
                selected = all[row]
            }
            first && (left || right) -> changeType(if (right) 1 else -1)
            !down && (back || (ok && selected == "SAVE")) -> closeEditor(true)
            !down && ok && selected == "CANCEL" -> closeEditor(false)
            !down && ok -> {
                items.getOrPut(selected) { 0.5f to 0.5f }
                moving = true
            }
        }
        editor?.invalidate()
        return true
    }

    private fun rows() = (fixed + items.keys).distinct() + listOf("SAVE", "CANCEL")

    private fun changeType(direction: Int) {
        if (selected == "SAVE" || selected == "CANCEL") return
        // -1 means off. Sticks only switch between on and off.
        val count = if (selected.startsWith("B")) types.size + 1 else 2
        val now = if (selected in items) (modes[selected] ?: 0) else -1
        val next = (now + 1 + direction + count) % count - 1
        if (next < 0) {
            items.remove(selected)
            modes.remove(selected)
        } else {
            items.getOrPut(selected) { 0.5f to 0.5f }
            modes[selected] = next
        }
    }

    private fun release() {
        mover?.let { handler.removeCallbacks(it) }
        mover = null
    }

    private fun hold(dx: Float, dy: Float) {
        release()
        val task = object : Runnable {
            var count = 0
            override fun run() {
                if (editor == null) return
                val step = if (count > 20) 0.02f else 0.005f
                move(dx * step, dy * step)
                editor?.invalidate()
                handler.postDelayed(this, if (count++ == 0) 350L else 60L)
            }
        }
        mover = task
        task.run()
    }

    private fun move(dx: Float, dy: Float) {
        val (x, y) = items[selected] ?: (0.5f to 0.5f)
        items[selected] = (x + dx).coerceIn(0f, 1f) to (y + dy).coerceIn(0f, 1f)
    }

    private fun label(name: String) = when (name) {
        "LS" -> "Left stick"; "RS" -> "Right stick"; "DPAD" -> "D-pad"
        "B304" -> "A"; "B305" -> "B"; "B307" -> "X"; "B308" -> "Y"
        "B310" -> "LB"; "B311" -> "RB"; "B312" -> "LT"; "B313" -> "RT"
        "B314" -> "Select"; "B315" -> "Start"
        "B544" -> "Up"; "B545" -> "Down"; "B546" -> "Left"; "B547" -> "Right"
        "SAVE" -> "Save and exit"; "CANCEL" -> "Cancel changes"
        else -> name
    }

    private fun openEditor(preset: String? = null) {
        if (game.isEmpty()) return toast("Open a game first")
        items = LinkedHashMap()
        modes.clear()
        (preset ?: prefs.getString(game, "")!!).split(";").filter { it.isNotEmpty() }.forEach {
            val (name, pos) = it.split(":")
            val (x, y) = pos.split(",")
            items[name] = x.toFloat() to y.toFloat()
            modes[name] = pos.split(",").getOrNull(2)?.toInt() ?: 0
        }
        selected = "LS"
        row = 0
        moving = false
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f; textAlign = Paint.Align.CENTER }
        val view = object : View(this) {
            override fun onDraw(c: Canvas) {
                c.drawColor(0x33000000)
                items.forEach { (name, p) ->
                    val x = p.first * width
                    val y = p.second * height
                    val active = name == selected
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = if (active) 6f else 3f
                    paint.color = if (active) Color.WHITE else Color.LTGRAY
                    if (active && moving) {
                        c.drawLine(x, 0f, x, height.toFloat(), paint)
                        c.drawLine(0f, y, width.toFloat(), y, paint)
                    }
                    c.drawCircle(x, y, 44f, paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(x, y, 5f, paint)
                    c.drawText(label(name), x, y - 54, paint)
                }
                paint.textAlign = Paint.Align.LEFT
                if (moving) {
                    val top = if ((items[selected]?.second ?: 0.5f) < 0.3f) height - 110f else 20f
                    paint.color = 0xDD111216.toInt()
                    c.drawRoundRect(width * 0.2f, top, width * 0.8f, top + 90, 20f, 20f, paint)
                    paint.color = Color.WHITE
                    c.drawText("${label(selected)}: arrows move, OK when done", width * 0.22f, top + 57, paint)
                } else {
                    val all = rows()
                    val rowHeight = minOf(48f, (height - 140f) / all.size)
                    // Show the list on the side away from the selected marker.
                    val x = if ((items[selected]?.first ?: 1f) < 0.5f) width - 540f else 20f
                    paint.color = 0xEE111216.toInt()
                    c.drawRoundRect(x, 10f, x + 520, 130 + rowHeight * all.size, 20f, 20f, paint)
                    paint.textSize = 26f
                    paint.color = Color.LTGRAY
                    c.drawText("Up/Down: choose   OK: place", x + 24, 48f, paint)
                    c.drawText("Left/Right: tap type   Back: save", x + 24, 84f, paint)
                    paint.textSize = rowHeight * 0.65f
                    all.forEachIndexed { i, name ->
                        val y = 110 + i * rowHeight
                        if (i == row) {
                            paint.color = Color.WHITE
                            c.drawRoundRect(x + 10, y, x + 510, y + rowHeight, 10f, 10f, paint)
                        }
                        paint.color = if (i == row) Color.BLACK else Color.WHITE
                        val state = if (name == "SAVE" || name == "CANCEL") ""
                            else if (name !in items) "off"
                            else if (name.startsWith("B")) types[modes[name] ?: 0] else "on"
                        c.drawText(label(name), x + 24, y + rowHeight * 0.75f, paint)
                        c.drawText(state, x + 320, y + rowHeight * 0.75f, paint)
                    }
                    paint.textSize = 34f
                }
                paint.textAlign = Paint.Align.CENTER
            }
        }
        windows.addView(view, WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT))
        editor = view
        apply()
    }

    private fun closeEditor(save: Boolean) {
        release()
        if (save) prefs.edit().putString(game,
            items.entries.joinToString(";") { "${it.key}:${it.value.first},${it.value.second},${modes[it.key] ?: 0}" }).apply()
        editor?.let { windows.removeView(it) }
        editor = null
        apply()
        toast(if (save) "Profile saved" else "Changes cancelled")
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
}
