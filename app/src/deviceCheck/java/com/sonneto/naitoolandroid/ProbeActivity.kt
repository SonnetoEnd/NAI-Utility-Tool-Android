package com.sonneto.naitoolandroid

import android.app.*
import android.content.Intent
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.graphics.Bitmap
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*

class OfflineApp : NaiApp(), ImageApi, Tokens {
    // The offline APK never requests superuser access. The local QA fixture drives
    // the fixed panel protocol through an adb reverse socket.
    internal override fun openPanel(): PanelLink {
        val socket = LocalSocket()
        socket.connect(LocalSocketAddress("nai_panel_test", LocalSocketAddress.Namespace.ABSTRACT))
        return PanelLink(socket.inputStream, socket.outputStream, { socket.isConnected }) { socket.close() }
    }
    internal override fun openShadeGuard() = openPanel()
    override fun createStudio() = Studio(this, this, this, foreground = true)
    override fun upscale(token: String, png: ByteArray): ByteArray = error("Offline")
    override fun read() = emptyList<String>()
    override fun save(tokens: List<String>) = Unit
    @Volatile var dimTestCount: Int? = null
    override fun balance(token: String): Balance {
        val used = dimTestCount ?: 0
        return Balance(10000L - used, 100 - used, 3)
    }
    override fun generate(token: String, settings: Options, cache: File, beforeSend: () -> Unit,
                          encode: (Reference) -> String): ByteArray {
        beforeSend()
        Thread.sleep(3800)
        dimTestCount = dimTestCount?.plus(1)
        return ByteArrayOutputStream().apply {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
    }
}

// Only compiled into the isolated, network-disabled QA APK.
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "NAI · 离线后台测试"; textSize = 24f })
        if (savedInstanceState != null) return
        val app = application as OfflineApp
        val mode = intent.getStringExtra("mode") ?: "finite"
        CoroutineScope(Dispatchers.Main).launch {
            delay(400)
            if (mode == "memcomp") {
                val manager = getSystemService(ActivityManager::class.java)
                val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
                val budget = MemoryBudget(info.totalMem, info.threshold)
                val (sample, plan) = withContext(Dispatchers.IO) {
                    InferenceMemory.preflight(manager, budget, gpu = true, warm = false)
                }
                Log.i("NaiMemory", "QA release=${android.system.Os.uname().release} sample=$sample " +
                    "androidMiB=${info.availMem/MIB} thresholdMiB=${info.threshold/MIB} plan=$plan")
                return@launch
            }
            if (mode == "tagger" || mode == "metadata" || mode.startsWith("pixai")) {
                try {
                    checkInspector(app,mode)
                    Log.i("NaiInspect","PASS $mode")
                    startActivity(Intent(app,MainActivity::class.java))
                } catch (e: Throwable) { Log.e("NaiInspect","FAIL",e) }
                return@launch
            }
            if (mode == "album" || mode == "choose") {
                try {
                    if (mode == "choose") chooseTestFolder(app) else checkAlbum(app)
                    Log.i("NaiAlbum","PASS")
                } catch (e: Throwable) { Log.e("NaiAlbum","FAIL",e) }
                return@launch
            }
            val vm = app.studio
            while (!vm.ready || vm.checking) delay(50)
            if (mode == "seedAlbum") {
                if (vm.history.isEmpty()) seedAlbum(vm)
                Log.i("NaiAlbum", "seeded=" + vm.library.load().size)
                return@launch
            }
            if (mode == "sr" || mode == "largeSr") {
                try {
                    if (mode == "sr") checkUpscale(vm) else checkLargeUpscale(vm, cacheDir)
                    Log.i("NaiSr", "PASS")
                    startActivity(Intent(app, MainActivity::class.java))
                } catch (e: Throwable) {
                    Log.e("NaiSr", "FAIL ${vm.upscale.message}", e)
                }
                return@launch
            }
            app.dimTestCount = if (mode == "dimPanel") 0 else null
            if (vm.accounts.isEmpty()) vm.connect("offline") {}
            while (vm.checking) delay(50)
            if (mode == "styleDraw") {
                try {
                    withTimeout(45000) {
                        val draft = Options(positive = "sky, clouds", negative = "fog", seed = "1234",
                            roles = listOf(Role(positive = "smile")))
                        vm.update(draft)
                        vm.enableStyle(StyleSource.BUILTIN, StyleSettings(count = 2, weighted = true,
                            low = 125, high = 125, negative = true))
                        val before = vm.history.size
                        vm.generate()
                        while (vm.working) delay(100)
                        check(vm.history.size == before + 1)
                        val single = vm.history.first()
                        check(single.forReuse(true) == draft && single.options.negative.startsWith("1.25::"))
                        check(vm.options == draft)
                        val names = "whate=3r, shirasu uni, wakeme yogurt, hanahiyo (hoimin)"
                        val custom = StyleSettings(4, 0, true, 25, 55, names, artistWeights = mapOf(
                            "whate=3r" to ArtistWeight(110, 110), "shirasu uni" to ArtistWeight(70, 85)))
                        vm.enableStyle(StyleSource.CUSTOM, custom)
                        val saved = app.getSharedPreferences("settings", 0).getString("customStyle", null)
                        check(json.fromJson(saved, StyleSettings::class.java) == custom)
                        vm.startAutomation(AutomationSettings(500,500,2))
                        while (vm.working) delay(100)
                        check(vm.history.size == before + 3 && vm.options == draft)
                        val pair = vm.history.take(2)
                        check(pair.first().stylePrefix != pair.last().stylePrefix)
                        for (record in pair) {
                            check(record.options.positive.endsWith(", sky, clouds") && record.forReuse(true) == draft)
                            val cards = record.stylePrefix!!.split(", ")
                            val weights = cards.associate { it.split("::")[1] to parseWeight(it.substringBefore("::"))!! }
                            check(weights.size == 4 && weights["whate=3r"] == 110)
                            check(weights.getValue("shirasu uni") in 70..85)
                            check(weights.getValue("wakeme yogurt") in 25..55)
                            check(weights.getValue("hanahiyo (hoimin)") in 25..55)
                        }
                        vm.disableStyle()
                    }
                    Log.i("NaiDraw", "PASS single + automation x2, persisted artist ranges, fixed weight and global fallback")
                } catch (e: Throwable) { Log.e("NaiDraw", "FAIL", e) }
                return@launch
            }
            vm.update(Options(positive = "offline"))
            val start = vm.history.size
            if (mode == "autoSr") {
                vm.startAutomation(AutomationSettings(500,500,2,upscale = true,fastUpscale = true,upscaleTenths = 25))
                withTimeout(60000) { while (vm.working) delay(100) }
                val added = vm.history.take(vm.history.size-start)
                val scaled = added.filter { it.enlargedBy != null }
                val valid = added.size == 4 && scaled.size == 2 && scaled.all {
                    it.width == 20 && it.height == 20 && it.options.width == vm.options.width &&
                        inspect(vm.library.image(it)).size == SrSize(20,20)
                }
                Log.i("NaiSr","automation originals=${added.size-scaled.size} enlarged=${scaled.size} valid=$valid")
                startActivity(Intent(app, MainActivity::class.java))
                return@launch
            }
            val manager = app.getSystemService(NotificationManager::class.java)
            val power = app.getSystemService(PowerManager::class.java)
            val flag = runCatching { Notification::class.java.getField("FLAG_PROMOTED_ONGOING").getInt(null) }.getOrDefault(0)
            if (mode == "single") vm.generate()
            else vm.startAutomation(AutomationSettings(1500,1500,when (mode) {
                "finite" -> 3
                "panel" -> 5
                "dimPanel" -> 10
                "longPanel" -> 40
                else -> 0
            }))
            if (mode in listOf("panel", "longPanel", "dimPanel")) startActivity(Intent(app, MainActivity::class.java))
            Log.i("NaiProbe","start $mode")
            val seen = mutableSetOf<String>()
            withTimeout(if (mode.endsWith("Panel")) 240000L else 30000L) {
                while (vm.working) {
                    val n = manager.activeNotifications.firstOrNull { it.id == 132 }?.notification
                    if (n != null) {
                        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
                        val chip = runCatching { Notification::class.java.getMethod("getShortCriticalText").invoke(n) }.getOrNull()
                        val row = "title=$title chip=$chip promoted=${n.flags and flag != 0} awake=${power.isInteractive}"
                        if (seen.add(row)) Log.i("NaiProbe", row)
                    }
                    if (mode == "unlimited" && vm.history.size - start >= 2) vm.stopAutomation()
                    delay(200)
                }
            }
            delay(700)
            Log.i("NaiProbe","done $mode saved=${vm.history.size-start} active=${manager.activeNotifications.size} awake=${power.isInteractive} seen=$seen")
        }
    }
}
