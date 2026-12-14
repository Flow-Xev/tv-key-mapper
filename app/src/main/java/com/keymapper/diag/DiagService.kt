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
    private var orb: View? = null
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
    private val received = Shizuku.OnBinderReceivedListener { connect() }
    private val dead = Shizuku.OnBinderDeadListener { engine = null; binding = false }
    private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> connect() }

    fun connect() {
        if (engine != null || binding || !Shizuku.pingBinder() ||
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return
        binding = true
        val args = Shizuku.UserServiceArgs(ComponentName(packageName, Engine::class.java.name))
            .daemon(false).processNameSuffix("engine").version(10)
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
            else "$profile;@cfg:${cfg.getFloat("size", 0.12f)},${cfg.getFloat("speed", 1f)}")
        updateOrb()
    }

    private fun overlay(view: View, w: Int, h: Int, place: Int) {
        windows.addView(view, WindowManager.LayoutParams(w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = place })
    }

    private fun updateOrb() {
        orb?.let { windows.removeView(it) }
        orb = null
        if (!cfg.getBoolean("orb", true) || game.isEmpty() || editor != null || menu != null) return
        val view = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (paused) 0xFF555555.toInt() else 0xFFC8CCD2.toInt())
                setStroke(4, Color.WHITE)
            }
            alpha = cfg.getFloat("alpha", 0.7f)
        }
        overlay(view, 48, 48, Gravity.TOP or Gravity.END)
        orb = view
    }

    private fun options() = listOf("Edit mappings", "Auto layout: shooter", "Auto layout: racing",
        "Auto layout: action", if (paused) "Resume mapping" else "Pause mapping",
        if (cfg.getBoolean("orb", true)) "Hide orb" else "Show orb", "Close")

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
        overlay(view, 520, 580, Gravity.CENTER)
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
                if (picked == 5) cfg.edit().putBoolean("orb", !cfg.getBoolean("orb", true)).apply()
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
        when {
            e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> if (first) hold(-1f, 0f) else if (!down) release()
            e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> if (first) hold(1f, 0f) else if (!down) release()
            e.keyCode == KeyEvent.KEYCODE_DPAD_UP -> if (first) hold(0f, -1f) else if (!down) release()
            e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> if (first) hold(0f, 1f) else if (!down) release()
            e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER ->
                if (!down) {
                    if (e.eventTime - e.downTime > 800) {
                        val next = (modes[selected] ?: 0) + 1
                        if (selected.startsWith("B") && selected in items && next < types.size)
                            modes[selected] = next
                        else { items.remove(selected); modes.remove(selected) }
                    } else {
                        val all = (fixed + items.keys).distinct()
                        selected = all[(all.indexOf(selected) + 1) % all.size]
                    }
                }
            e.keyCode == KeyEvent.KEYCODE_BACK -> if (!down) closeEditor(false)
            KeyEvent.isGamepadButton(e.keyCode) && e.scanCode > 0 -> if (first) {
                selected = "B${e.scanCode}"
                items.getOrPut(selected) { 0.5f to 0.5f }
            }
            else -> return false
        }
        editor?.invalidate()
        return true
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
                    if (active) {
                        c.drawLine(x, 0f, x, height.toFloat(), paint)
                        c.drawLine(0f, y, width.toFloat(), y, paint)
                    }
                    c.drawCircle(x, y, 44f, paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(x, y, 5f, paint)
                    c.drawText(label(name), x, y - 54, paint)
                }
                val type = if (selected !in items) "press an arrow to add it"
                    else if (selected.startsWith("B")) types[modes[selected] ?: 0] else "stick"
                // Keep the help panel away from the marker being placed.
                val top = if ((items[selected]?.second ?: 0.5f) < 0.3f) height - 190f else 20f
                paint.color = 0xDD111216.toInt()
                c.drawRoundRect(width * 0.15f, top, width * 0.85f, top + 160, 20f, 20f, paint)
                paint.color = Color.WHITE
                c.drawText("${label(selected)}: $type", width / 2f, top + 45, paint)
                c.drawText("Arrows: move    OK: next    Hold OK: change type", width / 2f, top + 95, paint)
                c.drawText("Shortcut: SAVE    Back: cancel", width / 2f, top + 140, paint)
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
