package com.houhou.tvcontrol

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import dadb.AdbKeyPair
import dadb.Dadb
import okio.source
import java.io.File
import java.util.concurrent.Executors

const val GTV = "com.google.android.apps.tv.launcherx"
const val WRAITH = "com.google.android.tungsten.setupwraith"

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private var adb: Dadb? = null
    private var lang = 0
    private var current = ""
    private var launchers = listOf<String>()
    private var message = ""
    private var busy = false
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }

    private fun t(ar: String, fr: String, en: String) = arrayOf(ar, fr, en)[lang]

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        lang = prefs.getInt("lang", 0)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render()
    }

    private fun card(text: String, color: String, click: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(20, 36, 20, 36)
        background = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = 36f }
        setOnClickListener { if (!busy) click() }
    }

    private fun lp(w: Int = -1) = LinearLayout.LayoutParams(w, -2, if (w == 0) 1f else 0f).apply { setMargins(10, 10, 10, 10) }

    private fun name(c: String) = when (val p = c.substringBefore('/')) {
        GTV -> "Google TV"
        else -> p
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 48, 24, 48)
            layoutDirection = if (lang == 0) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        fun add(v: View) = root.addView(v, lp())
        add(card("🌐 العربية / Français / English", "#37474F") {
            lang = (lang + 1) % 3; prefs.edit().putInt("lang", lang).apply(); message = ""; render()
        })
        val ip = EditText(this).apply {
            hint = t("عنوان IP للتيفي", "Adresse IP de la TV", "TV IP address")
            setText(prefs.getString("ip", ""))
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        add(ip)
        add(card("🔌 " + t("اتصال", "Connecter", "Connect"), "#1565C0") { connect(ip.text.toString().trim()) })
        if (message.isNotEmpty()) add(TextView(this).apply { text = message; textSize = 15f; setTextColor(Color.YELLOW) })
        if (adb != null) {
            add(card("🏠 " + t("اللانشر المفعل", "Launcher actif", "Active launcher") + ":\n" + name(current) +
                "\n📺 " + t("الافتراضي الأصلي", "Launcher d'origine", "Factory launcher") + ": Google TV", "#263238") { task { refresh() } })
            add(TextView(this).apply {
                text = t("اضغط على لانشر لجعله أساسيا", "Touchez un launcher pour le définir", "Tap a launcher to make it default")
                setTextColor(Color.LTGRAY)
            })
            launchers.filter { !it.startsWith("$GTV/") }.forEach { c ->
                val active = c.substringBefore('/') == current.substringBefore('/')
                add(card((if (active) "✅ " else "▫️ ") + name(c), if (active) "#2E7D32" else "#455A64") { confirm(name(c)) { setLauncher(c) } })
            }
            val tools = listOf(
                Triple("🧹\n" + t("غلق التطبيقات", "Fermer les applis", "Close apps"), "#6A1B9A") { cleanApps() },
                Triple("💾\n" + t("مسح الكاش", "Vider le cache", "Clear cache"), "#00695C") { run("pm trim-caches 999G") },
                Triple("📦\n" + t("تنصيب APK", "Installer APK", "Install APK"), "#EF6C00") { pick(1, "application/vnd.android.package-archive") },
                Triple("📁\n" + t("إرسال ملفات", "Envoyer fichiers", "Send files"), "#0277BD") { pick(2, "*/*") },
                Triple("⏻\n" + t("الطاقة", "Alimentation", "Power"), "#C62828") { power() },
                Triple("↩️\n" + t("رجوع Google TV", "Restaurer Google TV", "Restore Google TV"), "#5D4037") { confirm("Google TV") { restore() } })
            tools.chunked(2).forEach { pair ->
                val row = LinearLayout(this)
                pair.forEach { row.addView(card(it.first, it.second) { it.third() }, lp(0)) }
                root.addView(row)
            }
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#101418")); addView(root) })
    }

    private fun task(work: () -> Unit) {
        busy = true
        message = "⏳ " + t("جاري التنفيذ...", "En cours...", "Working..."); render()
        io.execute {
            val result = try { work(); "✔️ " + t("تم", "Terminé", "Done") } catch (e: Exception) { "❌ " + e.message }
            runOnUiThread { busy = false; message = result; render() }
        }
    }

    private fun sh(cmd: String): String {
        val r = adb!!.shell(cmd)
        if (r.exitCode != 0) throw Exception(r.allOutput.take(300))
        return r.output.trim()
    }

    private fun run(cmd: String) = task { sh(cmd) }

    private fun connect(ip: String) {
        if (ip.isEmpty()) return
        prefs.edit().putString("ip", ip).apply()
        task {
            val priv = File(filesDir, "adbkey"); val pub = File(filesDir, "adbkey.pub")
            if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
            adb?.close(); adb = null
            val d = Dadb.create(ip, 5555, AdbKeyPair.read(priv, pub))
            d.shell("echo ok")
            adb = d
            refresh()
        }
    }

    private val home = "-a android.intent.action.MAIN -c android.intent.category.HOME"

    private fun refresh() {
        current = sh("cmd package resolve-activity --brief $home").lines().last().trim()
        launchers = sh("cmd package query-activities --brief $home").lines().map { it.trim() }
            .filter { '/' in it && ' ' !in it && "FallbackHome" !in it && !it.startsWith("$WRAITH/") }.distinct()
    }

    private fun setLauncher(c: String) = task {
        sh("cmd package set-home-activity '$c'")
        // Google TV reclaims the Home button unless it is disabled
        try {
            sh("pm disable-user --user 0 $GTV")
            if (sh("pm list packages $WRAITH").isNotEmpty()) sh("pm disable-user --user 0 $WRAITH")
            sh("cmd package set-home-activity '$c'")
            sh("input keyevent KEYCODE_HOME")
        } catch (e: Exception) { enableGoogle(); throw e }
        refresh()
    }

    private fun enableGoogle() {
        adb!!.shell("pm enable $GTV")
        adb!!.shell("pm enable $WRAITH")
    }

    private fun restore() = task {
        enableGoogle()
        val main = sh("cmd package query-activities --brief $home").lines().map { it.trim() }.first { it.startsWith("$GTV/") }
        sh("cmd package set-home-activity '$main'")
        sh("input keyevent KEYCODE_HOME")
        refresh()
    }

    private fun cleanApps() = task {
        val keep = current.substringBefore('/')
        sh("for p in \$(pm list packages -3 | cut -d: -f2); do [ \$p != '$keep' ] && am force-stop \$p; done; am kill-all")
    }

    private fun confirm(what: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(what)
            .setMessage(t("تغيير اللانشر الأساسي؟", "Changer le launcher par défaut ?", "Change the default launcher?"))
            .setPositiveButton("OK") { _, _ -> yes() }.setNegativeButton("✖", null).show()
    }

    private fun power() {
        val items = arrayOf("😴 " + t("سكون / تشغيل", "Veille / Réveil", "Sleep / Wake"),
            "🔄 " + t("إعادة التشغيل", "Redémarrer", "Restart"), "⏻ " + t("إيقاف", "Éteindre", "Power off"))
        AlertDialog.Builder(this).setItems(items) { _, i ->
            run(arrayOf("input keyevent KEYCODE_POWER", "reboot", "reboot -p")[i])
        }.show()
    }

    private fun pick(code: Int, type: String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type)
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, code == 2), code)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null || adb == null) return
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        task { uris.forEach { if (code == 1) install(it) else send(it) } }
    }

    private fun install(uri: Uri) {
        val f = File(cacheDir, "install.apk")
        try {
            contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            adb!!.install(f)
        } finally { f.delete() }
    }

    private fun send(uri: Uri) {
        val file = contentResolver.query(uri, null, null, null, null)!!.use {
            it.moveToFirst(); it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        }.replace('/', '_')
        val type = contentResolver.getType(uri) ?: ""
        val dir = when { type.startsWith("image/") -> "Pictures"; type.startsWith("video/") -> "Movies"; else -> "Download" }
        contentResolver.openInputStream(uri)!!.source().use {
            adb!!.push(it, "/sdcard/$dir/$file", 420, System.currentTimeMillis())
        }
    }
}
