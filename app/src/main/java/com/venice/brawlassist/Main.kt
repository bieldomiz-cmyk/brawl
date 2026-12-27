package com.venice.brawlassist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import org.tukaani.xz.XZInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Prefs {
    lateinit var ctx: Context
    private fun p() = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    var dodge: Boolean
        get() = p().getBoolean("d", true)
        set(v) { p().edit().putBoolean("d", v).apply() }
    var attack: Boolean
        get() = p().getBoolean("a", true)
        set(v) { p().edit().putBoolean("a", v).apply() }
}

object Shell {
    fun root(): Boolean = exec("su -c id").contains("uid=0")
    fun exec(cmd: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val o = BufferedReader(InputStreamReader(p.inputStream)).readText()
        p.waitFor(); o
    } catch (e: Exception) { "" }
}

class Layout(w: Int, h: Int) {
    val joyX = w * 0.110f
    val joyY = h * 0.855f
    val joyLen = w * 0.115f
    val atkX = w * 0.855f
    val atkY = h * 0.885f
}

object Bootstrap {
    private const val DIR = "/data/local/tmp"
    private const val VER = "17.26.3"
    const val PKG = "com.supercell.brawlstars"

    fun install(ctx: Context, onStep: (String) -> Unit) {
        onStep("descargando frida...")
        fetch(ctx, "frida-server")
        fetch(ctx, "frida-inject")
        onStep("instalando...")
        push(ctx, "frida-server")
        push(ctx, "frida-inject")
        val js = File(ctx.filesDir, "dodge.js")
        ctx.assets.open("dodge.js").use { i -> js.outputStream().use { i.copyTo(it) } }
        Shell.exec("su -c 'cp ${js.absolutePath} $DIR/dodge.js'")
        enableAccessibility(ctx)
        onStep("listo")
    }

    private fun fetch(ctx: Context, name: String) {
        val dst = File(ctx.filesDir, name)
        if (dst.exists() && dst.length() > 1_000_000) return
        val url = "https://github.com/frida/frida/releases/download/$VER/$name-$VER-android-arm64.xz"
        var conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        var code = conn.responseCode
        var hops = 0
        while (code in 300..399 && hops++ < 5) {
            val loc = conn.getHeaderField("Location") ?: break
            conn = URL(loc).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            code = conn.responseCode
        }
        require(code == 200) { "HTTP $code" }
        conn.inputStream.use { raw ->
            XZInputStream(raw).use { xz -> dst.outputStream().use { xz.copyTo(it) } }
        }
    }

    private fun push(ctx: Context, name: String) {
        val src = File(ctx.filesDir, name)
        Shell.exec("su -c 'cp ${src.absolutePath} $DIR/$name'")
        Shell.exec("su -c 'chmod 755 $DIR/$name'")
    }

    fun start() {
        Shell.exec("su -c 'pkill -f frida-server'")
        Shell.exec("su -c '$DIR/frida-server -D'")
        Thread.sleep(1200)
        Shell.exec("su -c 'rm -f $DIR/state'")
        Shell.exec("su -c '$DIR/frida-inject -n $PKG -s $DIR/dodge.js -e'")
    }

    fun stop() {
        Shell.exec("su -c 'pkill -f frida-inject'")
        Shell.exec("su -c 'pkill -f frida-server'")
    }

    private fun enableAccessibility(ctx: Context) {
        val svc = "${ctx.packageName}/${ctx.packageName}.DodgeAccessibilityService"
        val cur = Shell.exec("su -c 'settings get secure enabled_accessibility_services'")
            .trim().takeIf { it.isNotEmpty() && it != "null" } ?: ""
        val all = if (cur.contains(ctx.packageName)) cur else "$cur:$svc".trimStart(':')
        Shell.exec("su -c 'settings put secure enabled_accessibility_services $all'")
        Shell.exec("su -c 'settings put secure accessibility_enabled 1'")
    }
}

class DodgeAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun swipe(cx: Float, cy: Float, dx: Float, dy: Float, len: Float) {
        val p = Path().apply { moveTo(cx, cy); lineTo(cx + dx * len, cy + dy * len) }
        dispatchGesture(build(p, 260), null, null)
    }

    fun tap(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y); lineTo(x + 1f, y) }
        dispatchGesture(build(p, 45), null, null)
    }

    private fun build(p: Path, d: Long) =
        GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, d)).build()

    companion object { @Volatile var instance: DodgeAccessibilityService? = null }
}

class HudService : Service() {

    private var wm: WindowManager? = null
    private var hud: View? = null
    private lateinit var lay: Layout
    private var lastSwipe = 0L
    private var lastTap = 0L
    @Volatile private var alive = true

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.ctx = applicationContext
        startForeground(1, notif())
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        lay = Layout(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        buildBubble()
        Bootstrap.start()
        consume()
    }

    private fun consume() {
        thread(isDaemon = true) {
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c",
                "su -c 'tail -f /data/local/tmp/state'"))
            BufferedReader(InputStreamReader(p.inputStream)).use { r ->
                while (alive) {
                    val v = (r.readLine() ?: break).trim().split(' ')
                    if (v.size < 3) continue
                    val dx = v[0].toFloatOrNull() ?: continue
                    val dy = v[1].toFloatOrNull() ?: continue
                    val dist = v[2].toFloatOrNull() ?: continue
                    val svc = DodgeAccessibilityService.instance ?: continue
                    val now = System.currentTimeMillis()

                    if (Prefs.dodge && (dx != 0f || dy != 0f) && now - lastSwipe > 100) {
                        lastSwipe = now
                        svc.swipe(lay.joyX, lay.joyY, dx, dy, lay.joyLen)
                    }
                    if (Prefs.attack && dist in 1f..800f && now - lastTap > 320) {
                        lastTap = now
                        svc.tap(lay.atkX, lay.atkY)
                    }
                }
            }
        }
    }

    private fun buildBubble() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC0D0D0D.toInt())
            setPadding(26, 26, 26, 26)
        }
        box.addView(TextView(this).apply {
            text = "BrawlAssist"; setTextColor(0xFF00FF9C.toInt()); setPadding(0, 0, 0, 14)
        })
        box.addView(Switch(this).apply {
            text = "Auto Dodge"; isChecked = Prefs.dodge
            setOnCheckedChangeListener { _, v -> Prefs.dodge = v }
        })
        box.addView(Switch(this).apply {
            text = "Auto Básico"; isChecked = Prefs.attack
            setOnCheckedChangeListener { _, v -> Prefs.attack = v }
        })
        box.addView(TextView(this).apply {
            text = "cerrar"; setTextColor(0xFFFF6B6B.toInt()); setPadding(0, 14, 0, 0)
            setOnClickListener { stopSelf() }
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = 36; y = 220
        }
        var ox = 0; var oy = 0
        box.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { ox = lp.x - e.rawX.toInt(); oy = lp.y - e.rawY.toInt(); false }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = e.rawX.toInt() + ox; lp.y = e.rawY.toInt() + oy
                    wm?.updateViewLayout(v, lp); true
                }
                else -> false
            }
        }
        hud = box
        wm?.addView(hud, lp)
    }

    private fun notif(): Notification {
        val c = NotificationChannel("h", "HUD", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(c)
        return Notification.Builder(this, "h").setContentTitle("BrawlAssist activo")
            .setSmallIcon(android.R.drawable.ic_menu_compass).build()
    }

    override fun onDestroy() {
        alive = false
        Bootstrap.stop()
        hud?.let { wm?.removeView(it) }
        super.onDestroy()
    }
}

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.ctx = applicationContext

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(56, 160, 56, 56)
        }
        val status = TextView(this).apply { setPadding(0, 0, 0, 48) }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "ACTIVAR"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                    return@setOnClickListener
                }
                status.text = "preparando..."
                thread {
                    if (!Shell.root()) {
                        runOnUiThread { status.text = "hace falta root" }; return@thread
                    }
                    try {
                        Bootstrap.install(this@MainActivity) { s ->
                            runOnUiThread { status.text = s }
                        }
                        runOnUiThread {
                            status.text = "activo. abre Brawl Stars"
                            startForegroundService(Intent(this@MainActivity, HudService::class.java))
                        }
                    } catch (e: Exception) {
                        runOnUiThread { status.text = "error: ${e.message}" }
                    }
                }
            }
        })
        setContentView(root)
        status.text = if (Shell.root()) "pulsa ACTIVAR" else "hace falta root"
    }
}
