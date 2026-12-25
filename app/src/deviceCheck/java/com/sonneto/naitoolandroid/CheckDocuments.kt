package com.sonneto.naitoolandroid

import android.database.MatrixCursor
import android.graphics.*
import android.content.Intent
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.util.Log
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File

// Only the isolated, offline APK exposes this test tree, rooted in its own cache.
class CheckDocuments : DocumentsProvider() {
    private val root get() = File(context!!.cacheDir, "testfolder").canonicalFile.apply { mkdirs() }
    private fun file(id: String) = File(root, id).canonicalFile.also {
        require(it.toPath().startsWith(root.toPath())) { "Invalid document id $id" }
    }
    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: emptyArray())
    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        file(documentId).toPath().startsWith(file(parentDocumentId).toPath())
    private fun rows(files: List<File>, projection: Array<out String>?) =
        MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID)).apply {
            files.forEach { f ->
                addRow(columnNames.map { col -> when (col) {
                    Document.COLUMN_DISPLAY_NAME -> f.name
                    Document.COLUMN_DOCUMENT_ID -> f.relativeTo(root).path
                    Document.COLUMN_MIME_TYPE -> if (f.isDirectory) Document.MIME_TYPE_DIR else "image/png"
                    Document.COLUMN_FLAGS -> Document.FLAG_DIR_SUPPORTS_CREATE
                    else -> null
                } })
            }
        }
    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        rows(listOf(file(documentId)), projection)
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        rows(file(parentDocumentId).listFiles().orEmpty().toList(), projection)
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        require(displayName !in listOf(".","..") && '/' !in displayName)
        val target = File(file(parentDocumentId), displayName)
        check(if (mimeType == Document.MIME_TYPE_DIR) target.mkdir() else target.createNewFile())
        return target.relativeTo(root).path
    }
    override fun renameDocument(documentId: String, displayName: String): String {
        require('/' !in displayName && displayName !in listOf(".",".."))
        val old = file(documentId)
        val next = File(old.parentFile,displayName)
        check(!next.exists() && old.renameTo(next))
        return next.relativeTo(root).path
    }
    override fun deleteDocument(documentId: String) { check(file(documentId).delete()) }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?) =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
}

internal suspend fun chooseTestFolder(app: OfflineApp) {
    val root = File(app.cacheDir,"testfolder/NAI-${System.nanoTime()}").apply { check(mkdirs()) }
    val tree = DocumentsContract.buildTreeDocumentUri(app.packageName + ".testfolder",root.name)
    val vm = app.studio
    app.grantUriPermission(app.packageName, tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    vm.output.choose(tree)
    withTimeout(10000) { while (vm.output.changing) delay(50) }
    check(vm.output.tree == tree && vm.output.granted && vm.output.name == root.name) { vm.output.error }
    Log.i("NaiAlbum","grant persisted")
}

internal suspend fun checkAlbum(app: OfflineApp) {
    val vm = app.studio
    withTimeout(10000) { while (!vm.ready || vm.checking) delay(50) }
    val tree = checkNotNull(vm.output.tree)
    val root = File(app.cacheDir, "testfolder/${vm.output.name}")
    check(vm.output.granted && tree.authority == app.packageName+".testfolder" && root.isDirectory)
    Log.i("NaiAlbum","grant restored after process restart")
    vm.connect("offline") {}
    while (vm.checking) delay(50)
    vm.update(Options(positive = "offline"))
    val start = vm.history.size
    vm.generate()
    withTimeout(30000) { while (vm.working) delay(100) }
    vm.startAutomation(AutomationSettings(500,500,2,upscale = true,fastUpscale = true,upscaleTenths = 25))
    withTimeout(60000) { while (vm.working) delay(100) }
    val added = vm.history.take(vm.history.size-start)
    check(added.size == 5 && added.count { it.enlargedBy != null } == 2)
    for (record in added) {
        val path = File(root,"${record.day()}/${record.outputName()}")
        check(path.isFile && path.readBytes().contentEquals(vm.library.image(record).readBytes()))
    }
    val saved = added.first()
    val old = saved.copy(date = saved.date - 86400000L * 3)
    check(vm.output.copy(old, vm.library.image(saved)))
    check(root.list()!!.toSet() == (added + old).map { it.day().toString() }.toSet())
    Log.i("NaiAlbum","verified 1 single, 2 automation, 2 upscale; dates=" + root.list()!!.toList())
    val collision = saved.copy(date = old.date - 86400000L)
    check(File(root,collision.day().toString()).createNewFile())
    check(!vm.output.copy(collision, vm.library.image(saved)) && vm.library.image(saved).isFile)
    vm.output.choose(null)
    while (vm.output.changing) delay(50)
    check(vm.output.tree == null)
    added.forEach { vm.library.delete(it) }
    seedAlbum(vm)
}

internal suspend fun seedAlbum(vm: Studio) {
    withContext(Dispatchers.IO) {
        repeat(12) { index ->
            val bmp = Bitmap.createBitmap(512,384,Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val hue = (212f + index * 43) % 360
            fun shade(s: Float,v: Float) = Color.HSVToColor(floatArrayOf(hue,s,v))
            p.shader = LinearGradient(0f,0f,0f,350f,shade(.6f,.62f),0xffffcb9b.toInt(),Shader.TileMode.CLAMP)
            canvas.drawPaint(p)
            p.shader = null
            p.color = 0xffffebbf.toInt()
            canvas.drawCircle(115f + index*83%260,134f,57f,p)
            repeat(3) { layer ->
                p.color = shade(.57f,.58f-layer*.15f)
                canvas.drawPath(Path().apply {
                    moveTo(0f,384f)
                    for (i in 0..6) lineTo(i*86f, 144f + layer*64 + (i*59 + index*31 + layer*52)%107)
                    lineTo(512f,384f); close()
                },p)
            }
            val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
            val raw = vm.library.save(png,Options(positive="mountains, sunset",width=512,height=384,seed=(10000+index).toString()))
            val rec = raw.copy(date = raw.date - (index/5)*86400000L - index*1000)
            File(vm.library.image(raw).parentFile, raw.image.substringBeforeLast('.')+".json").writeText(json.toJson(rec))
        }
    }
}
