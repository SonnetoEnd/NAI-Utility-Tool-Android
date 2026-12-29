package com.sonneto.naitoolandroid

import android.graphics.Bitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.activity.ComponentActivity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w393dp-h852dp-normal-long-notround-night-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmokeTest {
    // Headless model tests may have changed mutableStateOf without an active frame clock.
    // Publish outstanding writes before the next Robolectric activity installs its recomposer.
    @get:Rule(order = 0) val snapshots = object : org.junit.rules.TestWatcher() {
        private var observer: androidx.compose.runtime.snapshots.ObserverHandle? = null
        override fun starting(description: org.junit.runner.Description) {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val pending = java.util.concurrent.atomic.AtomicBoolean()
            observer = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver {
                if (pending.compareAndSet(false, true)) handler.post {
                    pending.set(false)
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                }
            }
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        override fun finished(description: org.junit.runner.Description) {
            observer?.dispose()
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private fun awaitReady(vm: Studio) {
        compose.waitUntil(15000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.ready && !vm.checking
        }
        compose.waitForIdle()
    }

    private fun capture(tag: String, sheet: String? = null) {
        val overlay = sheet?.let { (compose.onAllNodesWithText(it).onLast().fetchSemanticsNode().root as ViewRootForTest).view.rootView }
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888).also { val canvas = android.graphics.Canvas(it)
                view.draw(canvas)
                overlay?.draw(canvas) }
        }
        File("build/$tag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    @Test fun dimPreviewMovesBlanksAndExits(): Unit = with(compose) {
        val vm = Studio(activity.application)
        val brightness = activity.window.attributes.screenBrightness
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        onNodeWithContentDescription("设置").performClick()
        onNodeWithText("Root 关闭面板").performScrollTo().performClick()
        waitForIdle()
        check(Preferences(activity.application).rootPanel)
        onNodeWithText("Root 防下拉").assertDoesNotExist()
        onNodeWithText("低亮度信息屏").performClick()
        onNodeWithText("Root 防下拉").performScrollTo().performClick()
        waitForIdle()
        check(Preferences(activity.application).let { !it.rootPanel && !it.shadeGuard })
        onNodeWithContentDescription("关闭").performScrollTo().performClick()
        onNodeWithText("工具").performClick()
        onNodeWithText("试用 5 秒").performScrollTo().performClick()
        waitForIdle()
        check(vm.dimPanelVisible)
        onNodeWithText("电量 ", substring = true).assertIsDisplayed()
        val count = onNodeWithText("1/100")
        val before = count.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        onNodeWithText("V5  —").assertIsDisplayed()
        mainClock.advanceTimeBy(2350)
        count.assertDoesNotExist()
        mainClock.advanceTimeBy(500)
        val after = count.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        check(before.left != after.left && before.top != after.top)
        mainClock.advanceTimeBy(2300)
        count.assertDoesNotExist()
        check(!vm.dimPanelVisible && !vm.working && activity.window.attributes.screenBrightness == brightness)
    }

    @Test fun gallerySettings(): Unit = with(compose) {
        val app = activity.application
        val png = java.io.ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888).apply {
                eraseColor(0xff574695.toInt())
            }.compress(Bitmap.CompressFormat.PNG,100,out)
        }.toByteArray()
        val saved = Library(app).save(png,Options(positive="landscape",seed="12345"))
        val vm = Studio(app)
        setContent { StudioTheme(vm.preferences) { Generator(vm) } }
        awaitReady(vm)
        onNodeWithText("图库").performScrollTo().performClick()
        onNodeWithContentDescription("收藏").performClick()
        onNodeWithText("仅收藏").performClick()
        onNodeWithContentDescription("取消收藏").assertIsDisplayed()
        check(saved.image in Preferences(app).favorites)
        onNodeWithContentDescription("缩略图大小").performClick()
        onNodeWithText("默认").performClick()
        capture("album")
        onNodeWithContentDescription("设置").performClick()
        onNodeWithText("亮色").performClick()
        onNodeWithText("选择文件夹").assertExists()
        capture("settings","设置")
        onNodeWithText("CPU").performScrollTo().performClick()
        onNodeWithText("推理结束后卸载模型").performScrollTo().performClick()
        waitForIdle()
        check(Preferences(app).let { !it.taggerGpu && !it.unloadModels })
        onNodeWithText("GPU 优先").performClick()
        onNodeWithText("推理结束后卸载模型").performClick()
        waitForIdle()
        check(Preferences(app).let { it.taggerGpu && it.unloadModels })
        onNodeWithText("桌面壁纸取色").performScrollTo().performClick()
        onNodeWithText("暗色").performScrollTo().performClick()
        waitForIdle()
        check(Preferences(app).let { it.dynamic && it.appearance == Appearance.DARK })
        onNodeWithText("跟随系统").performScrollTo().performClick()
        onNodeWithContentDescription("关闭").performScrollTo().performClick()
        onNodeWithContentDescription("全屏浏览").performClick()
        onNodeWithContentDescription("退出预览").performClick()
        onNodeWithContentDescription("图片操作").performClick()
        onNodeWithText("图片信息").performClick()
        onNodeWithText("landscape").assertExists()
        onNodeWithText("返回图片操作").performScrollTo().performClick()
        onNodeWithText("仅使用种子").performScrollTo().performClick()
        waitForIdle()
        check(vm.options.seed == "12345" && vm.options.positive.isEmpty())
        check(vm.preferences.appearance == Appearance.SYSTEM)
        vm.library.delete(saved)
    }

    private fun seedPhotos(count: Int): Studio {
        val app = compose.activity.application
        val library = Library(app)
        val png = java.io.ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,out)
        }.toByteArray()
        repeat(count) { library.save(png, Options(seed = (it + 1).toString())) }
        return Studio(app)
    }

    @Test fun selectFilteredAlbumAndDeleteBatch(): Unit = with(compose) {
        val vm = seedPhotos(6)
        setContent { StudioTheme { AlbumScreen(vm) {} } }
        awaitReady(vm)
        val original = vm.history.toList()
        val visible = original.take(4).map { it.image }.toSet()
        runOnIdle { vm.preferences.favorite(visible, true) }
        onNodeWithText("仅收藏").performClick()
        val photos = onAllNodesWithContentDescription("图库图片", substring = true)
        photos[0].performTouchInput { longClick() }
        onNodeWithText("已选 1 张").assertExists()
        photos[1].performClick()
        onNodeWithText("已选 2 张").assertExists()
        onNodeWithText("全选").performClick()
        onNodeWithText("已选 4 张").assertExists()
        onNodeWithText("反选").performClick()
        onNodeWithText("已选 0 张").assertExists()
        onNodeWithText("删除").assertIsNotEnabled()
        photos[0].performClick()
        onNodeWithText("反选").performClick()
        onNodeWithText("已选 3 张").assertExists()
        onNodeWithText("删除").performClick()
        onNodeWithText("取消").performClick()
        check(vm.history == original)
        onNodeWithText("删除").performClick()
        onNodeWithText("确认删除").performClick()
        waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            !vm.deleting && vm.history.size == 3
        }
        check(vm.history == listOf(original.first()) + original.takeLast(2))
        check(vm.preferences.favorites == setOf(original.first().image))
        check(vm.library.load().toSet() == vm.history.toSet())
        onNodeWithText("仅收藏").performClick()
        onNodeWithContentDescription("多选").performClick()
        onNodeWithText("全选").performClick()
        onNodeWithText("收藏").performClick()
        check(vm.preferences.favorites == vm.history.map { it.image }.toSet())
        onNodeWithContentDescription("多选").performClick()
        onNodeWithText("全选").performClick()
        onNodeWithText("取消收藏").performClick()
        check(vm.preferences.favorites.isEmpty())
    }

    @Test fun deleteCurrentImmediatelyAndAdvance(): Unit = with(compose) {
        val vm = seedPhotos(4)
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        val original = vm.history.toList()
        runOnIdle {
            vm.selected = original[1]
            vm.preferences.favorite(original[1].image, true)
        }
        fun remove(item: Record, left: Int) {
            onNodeWithContentDescription("直接删除当前图片").performClick()
            onNodeWithText("删除这张图片？").assertDoesNotExist()
            waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.deleting && vm.history.size == left
            }
            waitForIdle()
            check(!vm.library.image(item).exists() && item !in vm.history)
        }
        onNodeWithText("图库").performScrollTo().performClick()
        onNodeWithContentDescription("全屏浏览").performClick()
        onNodeWithText("2 / 4", substring = true).assertExists()
        remove(original[1], 3)
        check(vm.preferences.favorites.isEmpty() && vm.selected == original[2])
        onNodeWithText("2 / 3", substring = true).assertExists()
        remove(original[2], 2)
        onNodeWithText("2 / 2", substring = true).assertExists()
        remove(original[3], 1)
        onNodeWithText("1 / 1", substring = true).assertExists()
        onNodeWithContentDescription("退出预览").performClick()
        onNodeWithContentDescription("返回生成").performClick()
        onNodeWithContentDescription("放大").performScrollTo().performClick()
        remove(original[0], 0)
        onNodeWithContentDescription("退出预览").assertDoesNotExist()
        check(vm.library.load().isEmpty() && vm.selected == null)
    }

    @Test fun autoDetectModelFolder(): Unit = with(compose) {
        val app=activity.application
        val dir=File(app.getExternalFilesDir("models"),PIXAI_ID).apply { mkdirs() }
        // Sparse placeholders check discovery only. Inference still verifies both hashes.
        val files=listOf(pixaiGraph,pixaiTable).map { spec ->
            val file=File(dir,spec.name)
            check(file.createNewFile())
            java.io.RandomAccessFile(file,"rw").use { it.setLength(spec.length) }
            file
        }
        try {
            val vm=Studio(app)
            awaitReady(vm)
            check(vm.inspector.models.tree?.scheme=="file")
            check(vm.inspector.models.location.endsWith("files/models/$PIXAI_ID"))
            check(vm.inspector.models.localAvailable)
        } finally { files.forEach { it.delete() } }
    }

    @Test fun inspectWithoutModel(): Unit = with(compose) {
        val vm=Studio(activity.application)
        setContent { StudioTheme(vm.preferences) { Generator(vm) } }
        awaitReady(vm)
        onNodeWithText("工具").performClick()
        onNodeWithText("检视").performScrollTo().performClick()
        onNodeWithText("选择图片").assertIsDisplayed()
        capture("inspect")
        onNodeWithText("配置反推模型").performClick()
        onNodeWithText("选择已有模型目录").assertExists()
        onNodeWithText("选择目录并下载").assertExists()
        capture("tagger","反推模型")
        onNodeWithContentDescription("关闭").performClick()
        onNodeWithContentDescription("返回").performClick()
        onNodeWithText("生成图片").assertIsDisplayed()
        check(vm.options==Options())
    }

    @Test fun controls() = with(compose) {
        val vm = Studio(activity.application)
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        waitForIdle()
        onNodeWithText("接入 API").assertIsDisplayed()
        capture("home")
        onNodeWithText("负面提示词").performClick()
        onNode(hasSetTextAction() and hasText("输入不希望出现的内容…")).performTextInput("blur")
        onNodeWithText("正面提示词").performClick()
        onNode(hasSetTextAction() and hasText("输入正面提示词…")).performTextInput("sunrise")
        onNodeWithContentDescription("宽增加").performScrollTo().performClick()
        waitForIdle()
        check(vm.options.negative == "blur" && vm.options.positive == "sunrise" && vm.options.width == 896)
        capture("dimensions")
        onNodeWithContentDescription("高级参数").performClick()
        capture("advanced", "高级参数")
        onNodeWithText("允许透明背景").performScrollTo().performClick()
        waitForIdle()
        check(!vm.options.transparent)
    }

    @Test fun toolsRouteToEditingAndImageWorkspaces(): Unit = with(compose) {
        val vm = Studio(activity.application)
        setContent { StudioTheme(vm.preferences) { Generator(vm) } }
        awaitReady(vm)
        onNodeWithContentDescription("单独编辑风格").performScrollTo().performClick()
        onNodeWithText("风格提示词").performScrollTo().performTextInput("lineart")
        waitForIdle()
        check(vm.options.stylePrompt == "lineart")
        onNodeWithContentDescription("合并风格到正面").performScrollTo().performClick()
        waitForIdle()
        check(vm.options.positive == "lineart" && vm.options.stylePrompt.isEmpty())
        onNodeWithText("工具").performClick()
        onNodeWithText("氛围迁移 · Vibe").assertExists()
        onNodeWithText("提示词辅助生成").assertExists()
        capture("tools","工具")
        onNodeWithText("重绘与增强").performScrollTo().performClick()
        onNodeWithContentDescription("返回").assertIsDisplayed()
        check(vm.redraw.visible)
        capture("redraw")
        onNodeWithContentDescription("返回").performClick()
        onNodeWithText("工具").performClick()
        onNodeWithText("后期").performScrollTo().performClick()
        onNodeWithContentDescription("返回生成").assertIsDisplayed()
        check(vm.post.visible)
        capture("post")
        onNodeWithContentDescription("返回生成").performClick()
        onNodeWithText("工具").performClick()
        onNodeWithText("通配符词库").performScrollTo().performClick()
        onNodeWithText("导入 TXT").assertExists()
        check(vm.history.isEmpty() && !vm.working)
    }

    @Test fun generateAndReopen(): Unit = with(compose) {
        val server = MockWebServer()
        server.start()
        try {
            val vault = object : Tokens {
                override fun read() = listOf("offline-test")
                override fun save(tokens: List<String>) {}
            }
            val response = """{"subscription":{"tier":3,"trainingStepsLeft":123,"usage":{"percent":75}}}"""
            server.enqueue(MockResponse().setBody(response))
            val vm = Studio(activity.application, NovelApi(server.url("/").toString().trimEnd('/')), vault)
            setContent { StudioTheme { Generator(vm) } }
            awaitReady(vm)
            val png = java.io.ByteArrayOutputStream().also { out ->
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(android.graphics.Color.CYAN)
                }.compress(Bitmap.CompressFormat.PNG,100,out)
            }.toByteArray()
            val file = File(activity.cacheDir,"test.png").apply { writeBytes(png) }
            val ref = vm.library.import(android.net.Uri.fromFile(file))
            val v45 = android.util.Base64.decode(vm.library.encode(ref,false),android.util.Base64.DEFAULT)
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(v45,0,v45.size)
            check(bitmap.width == 1024 && bitmap.height == 1536)
            runOnIdle {
                vm.saveShortcuts(listOf(Shortcut("mt", "mountains")))
                vm.update(Options(positive = "MT", negative = "mt", roles = listOf(Role("mt", "mT")), refs = listOf(ref)))
            }
            server.enqueue(MockResponse().setBody(response))
            server.enqueue(MockResponse().setBody(okio.Buffer().write(png)))
            server.enqueue(MockResponse().setBody(response))
            onNodeWithText("生成图片").performClick()
            waitForIdle()
            waitUntil(12000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.working
            }
            check(vm.history.size == 1) { "requests = ${server.requestCount}, account = ${vm.accountMessage}" }
            val rec = vm.library.load().single()
            check(rec.options.positive == "mountains" && rec.options.seed != "0")
            check(vm.library.image(rec).readBytes().contentEquals(png))
            check(server.takeRequest().path == "/user/data")
            check(server.takeRequest().path == "/user/data")
            val post = server.takeRequest()
            check(post.path == "/ai/generate-image")
            val payload = com.google.gson.JsonParser.parseString(post.body.readUtf8()).asJsonObject
            check(payload["input"].asString == "mountains" && vm.options.positive == "MT")
            check(payload["parameters"].asJsonObject["negative_prompt"].asString == "mountains")
            check(rec.options.roles.single() == Role("mountains","mountains"))
            check(server.takeRequest().path == "/user/data")
            onNodeWithText("复用参数").performClick()
            waitForIdle()
            check(vm.options == rec.options)
            vm.library.delete(rec)
            check(vm.library.load().isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun sendToUpscaleAndConfirmOfficial(): Unit = with(compose) {
        MockWebServer().use { server ->
            val vault = object : Tokens {
                override fun read() = listOf("offline-test")
                override fun save(tokens: List<String>) {}
            }
            val response = """{"subscription":{"tier":3,"trainingStepsLeft":123,"usage":{"percent":0}}}"""
            fun balance() = server.enqueue(MockResponse().setBody(response))
            fun picture(w: Int, h: Int) = java.io.ByteArrayOutputStream().also { out ->
                Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply {
                    eraseColor(android.graphics.Color.BLUE)
                }.compress(Bitmap.CompressFormat.PNG,100,out)
            }.toByteArray()
            balance()
            val vm = Studio(activity.application,NovelApi(server.url("/").toString().trimEnd('/')),vault)
            setContent { StudioTheme { Generator(vm) } }
            awaitReady(vm)
            val input = picture(63,65)
            val source = vm.library.save(input,Options())
            runOnIdle { vm.selected = source }
            onNodeWithContentDescription("编辑").performClick()
            onNodeWithText("发送到超分").assertIsEnabled().performClick()
            waitUntil(10000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.upscale.visible && !vm.upscale.loading
            }
            waitForIdle()
            check(vm.upscale.input?.file?.readBytes()?.contentEquals(input) == true) { vm.upscale.message }
            onNodeWithText("63 × 65").assertExists()
            onNodeWithText("126 × 130").assertExists()
            capture("upscale")
            onNodeWithText("NovelAI 2×").performScrollTo().performClick()
            runOnIdle { vm.protect(Protection(enabled = true)); vm.startUpscale(1) }
            check(server.requestCount == 1 && !vm.working)
            onNodeWithText("额度保护已拦截官方超分").assertExists()
            runOnIdle { vm.protect(Protection()); vm.startUpscale() }
            check(server.requestCount == 1 && !vm.working)
            balance()
            val result = picture(126,130)
            val zip = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(zip).use {
                it.putNextEntry(java.util.zip.ZipEntry("upscaled.png"))
                it.write(result)
            }
            server.enqueue(MockResponse().setBody(okio.Buffer().write(zip.toByteArray())))
            balance()
            onNodeWithText("开始超分",substring=true).performClick()
            onNodeWithText("确认上传").performClick()
            waitUntil(10000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.working && !vm.upscale.running
            }
            check(vm.upscale.result?.file?.readBytes()?.contentEquals(result) == true) { vm.upscale.message }
            check(server.requestCount == 4)
            server.takeRequest()
            server.takeRequest()
            val req = server.takeRequest()
            check(req.path == "/ai/upscale" && req.method == "POST" && req.getHeader("Accept") == "application/zip")
            val payload = com.google.gson.JsonParser.parseString(req.body.readUtf8()).asJsonObject
            check(payload["model"].asString == "nai-diffusion-5-curated" && payload["declared_blur_sigma"].asInt == 0)
            check(payload["image"].asString.isNotBlank())
            check(vm.library.image(source).readBytes().contentEquals(input))
            onNodeWithText("保存 PNG").assertIsEnabled()
            onNodeWithContentDescription("返回生成").performClick()
            onNodeWithText("工具").performClick()
            onNodeWithText("超分").performClick()
            onNodeWithText("超分结果").assertExists()
        }
    }

    @Test fun editMenu(): Unit = with(compose) {
        val vm = Studio(activity.application)
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        runOnIdle { vm.update(Options(positive = "Blue_SKY, BLUE_SKY", negative = "BLUR", width = 640,
            height = 640, steps = 43, roles = listOf(Role("Red_Hair")))) }
        fun edit() = onNodeWithContentDescription("编辑").performClick()
        edit()
        capture("edit","编辑")
        for (d in Destination.entries) onNodeWithText(d.label).assertIsNotEnabled()
        onNodeWithText("规范化提示词").performClick()
        capture("normalize","规范化提示词")
        onNodeWithText("应用").performScrollTo().performClick()
        waitForIdle()
        check(vm.options.positive == "blue sky" && vm.options.roles.single().positive == "red hair")
        edit()
        onNodeWithText("重置生成参数").performClick()
        onNodeWithText("重置").performClick()
        waitForIdle()
        check(vm.options.width == 640 && vm.options.steps == 28 && vm.options.negative == "blur")
        edit()
        onNodeWithText("清空全部提示词").performClick()
        onNodeWithText("清空").performClick()
        waitForIdle()
        check(vm.options == Options(width = 640,height = 640))
    }

    @Test fun styleAndShortcuts(): Unit = with(compose) {
        val vm = Studio(activity.application)
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        onNodeWithText("负面提示词").performClick()
        onNodeWithContentDescription("编辑").performClick()
        onNodeWithText("随机风格提示词").performClick()
        waitUntil(15000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            onAllNodesWithText("12,093", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        capture("style", "随机风格提示词")
        onNodeWithText("开启持续抽卡").performScrollTo().performClick()
        waitForIdle()
        check(vm.activeStyle == StyleSource.BUILTIN && vm.styleSettings.negative)
        check(vm.options.negative.isEmpty() && vm.options.positive.isEmpty())
        onNodeWithContentDescription("关闭持续抽卡").performClick()
        waitForIdle()
        val afterDisable = Studio(activity.application)
        awaitReady(afterDisable)
        check(vm.activeStyle == null && afterDisable.activeStyle == null)
        onNodeWithContentDescription("编辑").performClick()
        onNodeWithText("快捷提示词").performClick()
        onNode(hasSetTextAction() and hasText("简写")).performTextInput("sky")
        onNode(hasSetTextAction() and hasText("展开后的提示词")).performTextInput("blue sky, clouds")
        capture("shortcuts","快捷提示词")
        onNodeWithText("保存").performScrollTo().performClick()
        waitForIdle()
        val expected = listOf(Shortcut("sky","blue sky, clouds"))
        val afterSave = Studio(activity.application)
        awaitReady(afterSave)
        check(vm.shortcuts == expected && afterSave.shortcuts == expected)
    }

    @Test fun customStyleEditor(): Unit = with(compose) {
        val vm = Studio(activity.application)
        setContent { StudioTheme { Generator(vm) } }
        awaitReady(vm)
        onNodeWithContentDescription("编辑").performClick()
        onNodeWithText(StyleSource.CUSTOM.title).performClick()
        val names = "whate=3r, shirasu uni, wakeme yogurt, hanahiyo (hoimin)"
        onNodeWithText("开启持续抽卡").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("画师牌库")).performTextInput(names)
        onNodeWithText("已识别 4 位", substring = true).assertExists()
        val low = onNode(hasSetTextAction() and hasText("权重下限"))
        low.performTextReplacement("2.5")
        onNodeWithText("开启持续抽卡").assertIsNotEnabled()
        low.performTextReplacement("0.75")
        onNode(hasSetTextAction() and hasText("权重上限")).performTextReplacement("1.25")
        fun setRange(name: String, from: String, to: String) {
            onNodeWithText(name).performScrollTo().performClick()
            val lower = onNode(hasSetTextAction() and hasText("单独下限"))
            lower.performScrollTo().performTextReplacement("3")
            onNodeWithText("确定").assertIsNotEnabled()
            lower.performTextReplacement(from)
            onNode(hasSetTextAction() and hasText("单独上限")).performTextReplacement(to)
            onNodeWithText("确定").performScrollTo().performClick()
        }
        setRange("whate=3r", "1.1", "1.1")
        setRange("shirasu uni", "0.3", "0.55")
        onNodeWithText("2 位单独设置权重", substring = true).assertExists()
        onNodeWithText("1.1").assertExists()
        onNodeWithText("0.3–0.55").assertExists()
        onNodeWithText("换一组").performScrollTo().performClick()
        waitForIdle()
        capture("style-custom", StyleSource.CUSTOM.title)
        onNodeWithText("开启持续抽卡").performScrollTo().performClick()
        waitForIdle()
        val restored = Studio(activity.application)
        awaitReady(restored)
        check(restored.activeStyle == StyleSource.CUSTOM)
        check(restored.customStyleSettings == StyleSettings(3, 0, true, 75, 125, names,
            artistWeights = mapOf("whate=3r" to ArtistWeight(110,110), "shirasu uni" to ArtistWeight(30,55))))
        check(vm.options.positive.isEmpty())
        onNodeWithText("指定画师 · 每张抽 3 个 · 正面开头").performClick()
        onNodeWithText("whate=3r").performScrollTo().performClick()
        onNodeWithText("恢复全局范围").performScrollTo().performClick()
        onNodeWithText("1 位单独设置权重", substring = true).assertExists()
        onNode(hasSetTextAction() and hasText("画师牌库")).performTextReplacement("whate=3r, wakeme yogurt")
        onNodeWithText("已识别 2 位 · 0 位单独设置权重").assertExists()
        onNodeWithText("保存抽卡设置").performScrollTo().performClick()
        waitForIdle()
        check(vm.customStyleSettings.artistWeights.isEmpty())
        onNodeWithContentDescription("关闭持续抽卡").performClick()
        check(vm.activeStyle == null)
    }

    @Test fun automateTwoRequests(): Unit = with(compose) {
        MockWebServer().use { server ->
            val vault = object : Tokens {
                override fun read() = listOf("local-test")
                override fun save(tokens: List<String>) {}
            }
            val response = """{"subscription":{"tier":3,"trainingStepsLeft":150,"usage":{"percent":100}}}"""
            fun balance() = server.enqueue(MockResponse().setBody(response))
            val png = java.io.ByteArrayOutputStream().also { out ->
                Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,out)
            }.toByteArray()
            balance()
            repeat(2) {
                balance()
                server.enqueue(MockResponse().setBody(okio.Buffer().write(png)))
                balance()
            }
            val vm = Studio(activity.application,NovelApi(server.url("/").toString().trimEnd('/')),vault)
            setContent { StudioTheme { Generator(vm) } }
            awaitReady(vm)
            val draft = Options(positive = "mountains, sky", negative = "fog", seed = "1234", quality = false)
            runOnIdle {
                vm.update(draft)
                vm.enableStyle(StyleSource.CUSTOM, StyleSettings(count = 2, artists = "one, two"))
            }
            onNodeWithText("工具").performClick()
            onNodeWithText("自动化").performClick()
            capture("automation","自动化")
            onNode(hasSetTextAction() and hasText("最小间隔（秒）")).performTextReplacement("0.5")
            onNode(hasSetTextAction() and hasText("最大间隔（秒）")).performTextReplacement("0.5")
            onNode(hasSetTextAction() and hasText("请求次数")).performTextReplacement("2")
            onNodeWithText("运行").performScrollTo().performClick()
            onNodeWithText("开始生成").performClick()
            waitForIdle()
            check(vm.automation == AutomationSettings(500,500,2)) { "settings: ${vm.automation}" }
            waitUntil(10000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                vm.history.size == 2 && !vm.working
            }
            check(vm.autoProgress == null && vm.automation.limit == 2)
            check(server.requestCount == 7)
            check(vm.history.all { it.options.seed == "1234" } && vm.library.load().size == 2)
            check(vm.history.first() == vm.selected)
            check(vm.options == draft)
            check(vm.library.load().all { it.forReuse(true) == draft && it.forReuse(false) == it.options })
            check(vm.history.map { it.options }.toSet() == setOf(
                draft.copy(positive = "one, two, mountains, sky"),
                draft.copy(positive = "two, one, mountains, sky")
            ))
            val inputs = List(7) { server.takeRequest() }.filter { it.method == "POST" }
                .map { json.fromJson(it.body.readUtf8(), com.google.gson.JsonObject::class.java)["input"].asString }
            check(inputs == vm.history.reversed().map { it.options.positive })

            balance()
            server.enqueue(MockResponse().setBody(okio.Buffer().write(png)))
            balance()
            runOnIdle {
                vm.disableStyle()
                vm.update(Options(positive = "forest"))
                vm.startAutomation(AutomationSettings(60000,60000,0))
                vm.generate()
                vm.startAutomation(AutomationSettings())
            }
            waitUntil(15000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.autoProgress?.waitUntil != null
            }
            capture("running")
            runOnIdle { vm.preferences.protectShade(false) }
            onNodeWithText(" 伪息屏").performClick()
            onNodeWithText("1/∞").assertIsDisplayed()
            onNodeWithText("Anlas  150").assertIsDisplayed()
            onNodeWithText("V5  100%").assertIsDisplayed()
            onNodeWithText("成功 1 张  ·  失败 0 次").assertIsDisplayed()
            capture("dim-panel", "1/∞")
            onNodeWithText("1/∞").performTouchInput { doubleClick() }
            onNodeWithText("1/∞").assertDoesNotExist()
            check(vm.working && !vm.dimPanelVisible)
            onNodeWithText("停止 · 不限").performClick()
            waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.working
            }
            check(server.requestCount == 10 && vm.history.size == 3 && vm.selected!!.options.seed != "0")
            runOnIdle {
                vm.protect(Protection(enabled = true))
                vm.update(Options(positive = "blocked", steps = 45))
                vm.startAutomation(AutomationSettings())
            }
            waitForIdle()
            check(!vm.working && server.requestCount == 10)
        }
    }

    @Test fun quotaDetails(): Unit = with(compose) {
        val server = MockWebServer()
        server.start()
        try {
            val vault = object : Tokens {
                override fun read() = listOf("test-key")
                override fun save(tokens: List<String>) {}
            }
            server.enqueue(MockResponse().setBody("""{"subscription":{"tier":3,"trainingStepsLeft":{"fixedTrainingStepsLeft":10000,"purchasedTrainingSteps":8},"usage":{"percent":100}}}"""))
            val vm = Studio(activity.application, NovelApi(server.url("/").toString().trimEnd('/')), vault)
            setContent { StudioTheme { Generator(vm) } }
            awaitReady(vm)
            waitForIdle()
            check(vm.quota.points == 10008L) { vm.accountMessage }
            onNodeWithContentDescription("查看额度").performClick()
            onNodeWithText("按当前参数还能生成 ∞ 张图片").assertExists()
            onNodeWithText("大约还能生成 1,730 张图片").assertExists()
            capture("quota", "额度概览")
            onNodeWithText("额度管理").performClick()
            onNodeWithText("V5 额度已满").assertExists()
        } finally { server.shutdown() }
    }
}
