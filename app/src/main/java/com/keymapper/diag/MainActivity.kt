package com.keymapper.diag

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private val pages = listOf("Dashboard", "Controllers", "Game profiles", "Menu button", "Settings", "How to use")
    private var page = 0
    private val tabs = mutableListOf<TextView>()
    private var assigning = false
    private lateinit var content: LinearLayout
    private var live: TextView? = null
    private var sticks: TextView? = null
    private val seen = mutableListOf<String>()
    private val cfg by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val profiles by lazy { getSharedPreferences("profiles", MODE_PRIVATE) }
    private val granted = Shizuku.OnRequestPermissionResultListener { _, _ -> show() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { setBackgroundColor(0xFF08090B.toInt()) }
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 24, 32)
        }
        pages.forEachIndexed { i, name ->
            val item = card(name) {
                page = i
                assigning = false
                show()
                content.getChildAt(0)?.requestFocus()
            }
            tabs.add(item)
            side.addView(item, spaced())
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 48, 32)
        }
        root.addView(side, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(0, -1, 3f))
        setContentView(root)
        Shizuku.addRequestPermissionResultListener(granted)
        side.getChildAt(0).requestFocus()
    }

    override fun onResume() { super.onResume(); show() }
    override fun onDestroy() { Shizuku.removeRequestPermissionResultListener(granted); super.onDestroy() }

    private fun spaced() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 16 }

    private fun shape(fill: Int, line: Int, width: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = 20f; setStroke(width, line)
    }

    private fun card(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 20f
        setTextColor(0xFFF2F3F5.toInt())
        setPadding(32, 24, 32, 24)
        isFocusable = true
        isClickable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(0xFF2B2E35.toInt(), -1, 4))
            addState(intArrayOf(android.R.attr.state_activated), shape(0xFF23262C.toInt(), 0xFFC8CCD2.toInt(), 2))
            addState(intArrayOf(), shape(0xFF15171B.toInt(), 0xFF2C2F36.toInt(), 1))
        }
        setOnClickListener { action() }
    }

    private fun add(label: String, action: () -> Unit = {}) =
        card(label, action).also { content.addView(it, spaced()) }

    private fun show() {
        val focus = content.indexOfChild(currentFocus)
        content.removeAllViews()
        tabs.forEachIndexed { i, tab -> tab.isActivated = i == page }
        live = null
        sticks = null
        DiagService.instance?.connect()
        when (page) {
            0 -> dashboard()
            1 -> controllers()
            2 -> games()
            3 -> shortcut()
            4 -> settings()
            else -> help()
        }
        if (focus >= 0) content.getChildAt(minOf(focus, content.childCount - 1))?.requestFocus()
    }

    private fun pads() = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
        .filter { it.supportsSource(InputDevice.SOURCE_GAMEPAD) || it.supportsSource(InputDevice.SOURCE_JOYSTICK) }

    private fun dashboard() {
        val running = Shizuku.pingBinder()
        val ready = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        add("Touch engine\n${if (ready) if (DiagService.instance?.connected == true) "Connected" else "Allowed, press to refresh" else if (running) "Press to allow Shizuku" else "Start Shizuku over ADB"}") {
            if (Shizuku.pingBinder() && !ready) Shizuku.requestPermission(1) else show()
        }
        add("Accessibility\n${if (DiagService.instance != null) "On" else "Off, press to open settings"}") {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            catch (e: Exception) { add("This box has no accessibility screen. Enable the service with ADB.") }
        }
        add("Controller\n${pads().joinToString { it.name }.ifEmpty { "Not connected" }}") { show() }
    }

    private fun controllers() {
        add("Status (press to refresh)\n" +
            (DiagService.instance?.status() ?: "Accessibility is OFF")) { show() }
        pads().forEach { add("${it.name}\nConnected") }
        live = add("Press a controller button")
        sticks = add("Move a stick")
    }

    private fun games() {
        val saved = profiles.all.filter { it.key.contains('.') && (it.value as? String)?.isNotEmpty() == true }
        if (saved.isEmpty()) add("No profiles yet\nOpen a game and press your shortcut")
        saved.keys.forEach { id ->
            val name = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(id, 0)).toString()
            } catch (e: Exception) { id }
            add("Play $name") {
                (packageManager.getLeanbackLaunchIntentForPackage(id)
                    ?: packageManager.getLaunchIntentForPackage(id))?.let { startActivity(it) }
            }
            var sure = false
            lateinit var delete: TextView
            delete = add("Delete $name profile") {
                if (sure) { profiles.edit().remove(id).apply(); show() }
                else { sure = true; delete.text = "Press again to delete $name" }
            }
        }
    }

    private fun help() {
        add("1. Open your game and press your shortcut")
        add("2. Pick an Auto layout, or Edit mappings")
        add("3. Choose a button, press OK, move it with arrows, press OK")
        add("4. Choose Save and exit")
    }

    private fun shortcut() {
        val key = KeyEvent.keyCodeToString(cfg.getInt("shortcut", KeyEvent.KEYCODE_MENU))
        add("Current: $key\nPress: open menu. Hold: pause or resume.")
        add(if (assigning) "Now press the button you want" else "Set a new button (remote or controller)") { assigning = true; show() }
    }

    private fun settings() {
        fun choice(title: String, key: String, start: Float, values: List<Float>, names: List<String>) {
            val index = values.indexOf(cfg.getFloat(key, start)).coerceAtLeast(0)
            add("$title\n${names[index]}") {
                cfg.edit().putFloat(key, values[(index + 1) % values.size]).apply()
                DiagService.instance?.apply()
                show()
            }
        }
        choice("Stick size", "size", 0.12f, listOf(0.08f, 0.12f, 0.16f), listOf("Small", "Medium", "Large"))
        choice("Right stick", "speed", 1f, listOf(0f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f),
            listOf("Joystick", "Camera 0.5x", "Camera 0.75x", "Camera 1x", "Camera 1.5x", "Camera 2x", "Camera 3x"))
        choice("Stick deadzone", "deadzone", 0.2f, listOf(0.1f, 0.15f, 0.2f, 0.3f),
            listOf("Tight (sensitive)", "Small", "Normal", "Wide (for drifting sticks)"))
        choice("Stick response", "curve", 1.6f, listOf(1f, 1.6f, 2.2f),
            listOf("Linear", "Balanced", "Precise near center"))
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val navigation = e.keyCode in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        if (assigning && down && !navigation) {
            cfg.edit().putInt("shortcut", e.keyCode).apply()
            assigning = false
            show()
            return true
        }
        if (page == 1 && down && e.repeatCount == 0) {
            // Show every key, including ones from virtual or phone gamepads.
            seen.add(0, "${KeyEvent.keyCodeToString(e.keyCode)}  scan ${e.scanCode}  ${e.device?.name ?: "unknown"}")
            if (seen.size > 6) seen.removeAt(seen.lastIndex)
            live?.text = seen.joinToString("\n")
        }
        if (page == 1 && KeyEvent.isGamepadButton(e.keyCode)) return true
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        val view = sticks
        if (view == null || !e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return super.dispatchGenericMotionEvent(e)
        fun v(a: Int) = "%.1f".format(e.getAxisValue(a))
        view.text = "Left ${v(0)}, ${v(1)}\nRight ${v(11)}, ${v(14)} / ${v(12)}, ${v(13)}\nD-pad ${v(15)}, ${v(16)}"
        return true
    }
}
