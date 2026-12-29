package com.sonneto.naitoolandroid

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class Appearance(val title: String) {
    SYSTEM("跟随系统"), LIGHT("亮色"), DARK("暗色");
    fun isDark(systemDark: Boolean) = this == DARK || (this == SYSTEM && systemDark)
}

class Preferences(context: Context) {
    private val store = context.getSharedPreferences("preferences", 0)
    private inner class Flag(private val key: String, default: Boolean) {
        private var value by mutableStateOf(store.getBoolean(key, default))
        operator fun getValue(owner: Preferences, property: kotlin.reflect.KProperty<*>) = value
        operator fun setValue(owner: Preferences, property: kotlin.reflect.KProperty<*>, next: Boolean) {
            value = next
            store.edit().putBoolean(key, next).apply()
        }
    }
    var autoComplete by Flag("autoComplete", true)
    var weightHighlight by Flag("weightHighlight", true)
    var wildcardsEnabled by Flag("wildcardsEnabled", true)
    var explicitWildcards by Flag("explicitWildcards", true)
    var stripRoleCounts by Flag("stripRoleCounts", true)
    var streaming by Flag("streaming", false)
    var autoScroll by Flag("autoScroll", true)
    var showSpinner by Flag("showSpinner", true)
    var privateResults by Flag("privateResults", false)
    var cleanImages by Flag("cleanImages", false)
    var rememberDraft by Flag("rememberDraft", true)
    var recycleImages by Flag("recycleImages", true)
    var protectNew by Flag("protectNew", false)
    var freezeFavorites by Flag("freezeFavorites", false)
    var routing by mutableStateOf(Routing.entries.find { it.name == store.getString("routing", null) } ?: Routing.SMART)
        private set
    fun route(mode: Routing) {
        routing = mode
        store.edit().putString("routing", mode.name).apply()
    }
    var rootPanel by mutableStateOf(store.getBoolean("rootPanel", false))
        private set
    var shadeGuard by mutableStateOf(store.getBoolean("shadeGuard", true))
        private set

    fun protectShade(enabled: Boolean) {
        shadeGuard = enabled
        store.edit().putBoolean("shadeGuard", enabled).apply()
    }

    fun selectRootPanel(enabled: Boolean) {
        rootPanel = enabled
        store.edit().putBoolean("rootPanel", enabled).apply()
    }

    var taggerGpu by mutableStateOf(store.getBoolean("taggerGpu",true))
        private set
    var unloadModels by mutableStateOf(store.getBoolean("unloadModels",true))
        private set

    fun taggerBackend(gpu: Boolean) {
        if (taggerGpu==gpu) return
        taggerGpu=gpu
        store.edit().putBoolean("taggerGpu",gpu).apply()
        LocalModels.release()
    }
    fun autoUnload(enabled: Boolean) {
        unloadModels=enabled
        store.edit().putBoolean("unloadModels",enabled).apply()
        if (enabled) LocalModels.release()
    }
    var appearance by mutableStateOf(Appearance.entries.find { it.name == store.getString("theme", "") } ?: Appearance.SYSTEM)
        private set
    var dynamic by mutableStateOf(store.getBoolean("dynamic", false))
        private set
    var thumbnail by mutableIntStateOf(store.getInt("thumbnail", 120).coerceIn(80,320))
        private set
    var favorites by mutableStateOf(store.getStringSet("favorites", null).orEmpty().toSet())
        private set

    fun theme(value: Appearance) {
        appearance = value
        store.edit().putString("theme", value.name).apply()
    }
    fun wallpaper(enabled: Boolean) {
        dynamic = enabled
        store.edit().putBoolean("dynamic", enabled).apply()
    }
    fun resize(value: Int) {
        thumbnail = value.coerceIn(80,320)
        store.edit().putInt("thumbnail", thumbnail).apply()
    }
    fun favorite(image: String, enabled: Boolean) {
        favorite(setOf(image), enabled)
    }

    fun favorite(images: Set<String>, enabled: Boolean) {
        favorites = if (enabled) favorites + images else favorites - images
        store.edit().putStringSet("favorites", favorites).apply()
    }
}

internal val Record.mime get() = when (image.substringAfterLast('.')) {
    "webp" -> "image/webp"
    "jpg", "jpeg" -> "image/jpeg"
    else -> "image/png"
}

private val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
internal fun Record.outputName(): String {
    val stamp = Instant.ofEpochMilli(date).atZone(ZoneId.systemDefault()).format(timestamp)
    val prefix = if (enlargedBy == null) "NAI" else "NAI-SR"
    return "$prefix-$stamp-${image.take(8)}.${image.substringAfterLast('.')}"
}

internal fun treeRoot(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(
    tree, DocumentsContract.getTreeDocumentId(tree)
)

internal fun datedDirectory(resolver: android.content.ContentResolver, tree: Uri, record: Record): Uri {
    val day = record.day().toString()
    val root = treeRoot(tree)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_DOCUMENT_ID)
    requireNotNull(resolver.query(children, columns, null, null, null)).use { rows ->
        while (rows.moveToNext()) {
            if (rows.getString(0) == day) {
                check(rows.getString(1) == Document.MIME_TYPE_DIR)
                return DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(2))
            }
        }
    }
    return requireNotNull(DocumentsContract.createDocument(resolver, root, Document.MIME_TYPE_DIR, day))
}

class OutputFolder(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("destination", 0)
    private val resolver = context.contentResolver
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    var tree by mutableStateOf(prefs.getString("tree", null)?.let(Uri::parse))
        private set
    var name by mutableStateOf(prefs.getString("name", "").orEmpty())
        private set
    var error by mutableStateOf("")
        private set
    var changing by mutableStateOf(false)
        private set
    val granted get() = tree?.let { uri ->
        resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
    } ?: true

    private fun releaseFolder(uri: Uri) {
        if (context.getSharedPreferences("pixai",0).getString("tree",null) != uri.toString() && !context.usesCustomOnnxTree(uri))
            runCatching { resolver.releasePersistableUriPermission(uri,flags) }
    }

    fun choose(next: Uri?) {
        if (changing) return
        changing = true
        val old = tree
        scope.launch {
            try {
                val label = withContext(Dispatchers.IO) {
                    val title = if (next != null) {
                        resolver.takePersistableUriPermission(next, flags)
                        val root = treeRoot(next)
                        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
                        resolver.query(root, columns, null, null, null).use { c ->
                            check(c != null && c.moveToFirst() &&
                                (c.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE) != 0)
                            val id = DocumentsContract.getTreeDocumentId(next)
                            if (next.authority == "com.android.externalstorage.documents")
                                id.replace("primary:", "内部存储/") else c.getString(0) ?: id
                        }
                    } else ""
                    check(prefs.edit().putString("tree", next?.toString()).putString("name", title).commit())
                    if (old != null && next != old) releaseFolder(old)
                    title
                }
                name = label
                tree = next
                error = ""
            } catch (_: Exception) {
                if (next != null && next != old) releaseFolder(next)
                error = "无法取得文件夹写入权限，原设置已保留。请重新选择。"
            } finally { changing = false }
        }
    }

    // The private history record is committed first. Failure here must not retry generation.
    suspend fun copy(record: Record, source: File): Boolean {
        val destination = tree ?: return true
        return try {
            withContext(Dispatchers.IO) {
                val doc = requireNotNull(DocumentsContract.createDocument(resolver,
                    datedDirectory(resolver, destination, record), record.mime, record.outputName()))
                try {
                    requireNotNull(resolver.openOutputStream(doc, "w")).use { out ->
                        source.inputStream().use { it.copyTo(out) }
                    }
                } catch (e: Exception) {
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    throw e
                }
            }
            error = ""
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "未能写入自定义目录，图片已保留在应用图库。请检查权限和剩余空间。"
            false
        }
    }
}
