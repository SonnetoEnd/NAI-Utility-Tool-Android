package com.sonneto.naitoolandroid

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.*

interface Tokens {
    fun read(): List<String>
    fun save(tokens: List<String>)
}

class KeyVault(context: Context, storage: String = "api") : Tokens {
    private val prefs = context.getSharedPreferences(storage, Context.MODE_PRIVATE)
    private val alias = "nai.accounts.v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    override fun read(): List<String> {
        val value = prefs.getString("sealed", null) ?: return emptyList()
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8).lines()
    }

    override fun save(tokens: List<String>) {
        if (tokens.isEmpty()) {
            check(prefs.edit().clear().commit())
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(tokens.joinToString("\n").toByteArray())
        check(prefs.edit().putString("sealed", Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }
}

data class Record(val image: String, val date: Long, val options: Options,
                  val enlargedBy: String? = null, val actualWidth: Int = 0, val actualHeight: Int = 0,
                  val stylePrefix: String? = null, val negativeStyle: Boolean = false) {
    val width get() = actualWidth.takeIf { it > 0 } ?: options.width
    val height get() = actualHeight.takeIf { it > 0 } ?: options.height
    val temporary get() = image.startsWith("temp-")

    // Preserve the full recorded prompt for exact reuse when drawing is off.
    fun forReuse(drawing: Boolean): Options {
        if (!drawing || stylePrefix == null) return options
        fun tail(text: String) = if (text == stylePrefix) "" else text.removePrefix("$stylePrefix, ")
        return if (negativeStyle) options.copy(negative = tail(options.negative))
            else options.copy(positive = tail(options.positive))
    }
}

class Library(private val context: Context) {
    private val base = context.filesDir
    private val photos = File(base, "history").apply { mkdirs() }
    private val trash = File(base, "recycle").apply { mkdirs() }
    private val temporary = File(context.cacheDir, "private-results").apply { mkdirs() }
    private val refs = File(base, "references").apply { mkdirs() }
    private val draft = AtomicFile(File(base, "draft.json"))

    fun image(record: Record) = File(if (record.temporary) temporary else photos, record.image)
    fun recycled(record: Record) = File(trash, record.image)
    fun clearDraft() = draft.delete()
    fun source(ref: Reference) = File(refs, ref.file)
    fun readDraft() = runCatching { json.fromJson(String(draft.readFully()), Options::class.java) }.getOrNull() ?: Options()
    fun saveDraft(options: Options) {
        val stream = draft.startWrite()
        try {
            stream.write(json.toJson(options).toByteArray())
            draft.finishWrite(stream)
        } catch (e: Exception) {
            draft.failWrite(stream)
            throw e
        }
    }

    fun load(deleted: Boolean = false): List<Record> {
        val folder = if (deleted) trash else photos
        return folder.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { file ->
            runCatching {
                val record = json.fromJson(file.readText(), Record::class.java)
                require(record.image == File(record.image).name && record.image.substringBeforeLast('.') == file.nameWithoutExtension)
                val target = File(folder, record.image)
                // A process interruption between the two renames is recoverable using the metadata location.
                if (!target.exists()) File(if (deleted) photos else trash, record.image).renameTo(target)
                record.takeIf { target.isFile }
            }.getOrNull()
        }.sortedByDescending { it.date }
    }

    fun move(record: Record, toTrash: Boolean) {
        require(!record.temporary)
        val src = if (toTrash) photos else trash
        val dst = if (toTrash) trash else photos
        val name = record.image.substringBeforeLast('.') + ".json"
        val from = File(src, record.image)
        val to = File(dst, record.image)
        check(!to.exists() && !File(dst, name).exists() && from.renameTo(to))
        if (!File(src, name).renameTo(File(dst, name))) {
            to.renameTo(from)
            throw java.io.IOException("无法移动图库记录")
        }
    }

    fun cleanup(draft: Options, history: List<Record>) {
        temporary.listFiles()?.forEach { it.delete() }
        val used = (draft.refs + history.flatMap { it.options.refs }).map { it.file }.toSet()
        refs.listFiles()?.filterNot { it.name in used }?.forEach { it.delete() }
    }

    fun save(data: ByteArray, options: Options, stylePrefix: String? = null, negativeStyle: Boolean = false,
             privateMode: Boolean = false, clean: Boolean = false, label: String? = null,
             date: Long = System.currentTimeMillis()): Record {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, info)
        require(info.outWidth > 0 && info.outHeight > 0) { "图片数据损坏" }
        val ext = if (clean) "png" else when (info.outMimeType) { "image/webp" -> "webp"; "image/jpeg" -> "jpg"; else -> "png" }
        val id = (if (privateMode) "temp-" else "") + UUID.randomUUID()
        val record = Record("$id.$ext", date, options, enlargedBy = label,
            actualWidth = if (label != null) info.outWidth else 0, actualHeight = if (label != null) info.outHeight else 0,
            stylePrefix = stylePrefix, negativeStyle = negativeStyle)
        val meta = File(photos, "$id.tmp")
        try {
            if (!clean) image(record).writeBytes(data)
            else {
                require(info.outWidth.toLong() * info.outHeight <= 24_000_000L) { "图片过大，无法清理元数据" }
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size,
                    BitmapFactory.Options().apply { inMutable = true }))
                try {
                    clearHiddenParameters(bitmap)
                    image(record).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            if (!privateMode) {
                meta.writeText(json.toJson(record))
                check(meta.renameTo(File(photos, "$id.json")))
            }
            return record
        } catch (failure: Throwable) {
            meta.delete()
            image(record).delete()
            throw failure
        }
    }

    fun saveEnlarged(png: File, source: Record, size: SrSize, model: String): Record {
        val id = (if (source.temporary) "temp-" else "") + UUID.randomUUID()
        val record = source.copy(image = "$id.png", date = System.currentTimeMillis(), enlargedBy = model,
            actualWidth = size.width, actualHeight = size.height)
        if (source.temporary) {
            check(png.renameTo(image(record)))
            return record
        }
        val temp = File(photos, "$id.tmp")
        try {
            temp.writeText(json.toJson(record))
            check(png.renameTo(image(record)))
            if (!temp.renameTo(File(photos, "$id.json"))) {
                image(record).delete()
                throw java.io.IOException("无法保存超分记录")
            }
        } finally { temp.delete() }
        return record
    }

    fun delete(record: Record, deleted: Boolean = false) {
        val file = if (deleted) recycled(record) else image(record)
        check(!file.exists() || file.delete())
        if (!record.temporary) File(file.parentFile, record.image.substringBeforeLast('.') + ".json").delete()
    }

    fun import(uri: Uri): Reference {
        val file = File(refs, UUID.randomUUID().toString())
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, info)
            require(info.outWidth > 0 && info.outHeight > 0) { "无法识别这张图片" }
            return Reference(file.name)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    fun encode(ref: Reference, v5: Boolean): String {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source(ref))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = max(info.size.width, info.size.height)
            if (long > 4096 || info.size.width.toLong() * info.size.height > 6_000_000) {
                val ratio = min(4096.0 / long, sqrt(6_000_000.0 / info.size.width / info.size.height))
                decoder.setTargetSize(max(1, (info.size.width * ratio).roundToInt()), max(1, (info.size.height * ratio).roundToInt()))
            }
        }
        val (width, height) = if (v5) bestSize(bmp.width, bmp.height) else 1024 to 1536
        val w = width.toDouble() / bmp.width
        val h = height.toDouble() / bmp.height
        val ratio = if (v5) max(w, h) else min(w, h)
        fun scaled(n: Int) = (if (v5) (n * ratio).roundToInt() else (n * ratio).toInt()).coerceAtLeast(1)
        val dw = scaled(bmp.width)
        val dh = scaled(bmp.height)
        val x = (width - dw) / 2
        val y = (height - dh) / 2
        val target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(target)
            if (!v5) canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bmp, null, Rect(x, y, x + dw, y + dh), Paint(Paint.FILTER_BITMAP_FLAG))
            val bytes = ByteArrayOutputStream()
            check(target.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally {
            target.recycle()
            bmp.recycle()
        }
    }
}

// All 97 V5 targets have sides in 64px units, with at most 256 blocks.
internal fun bestSize(width: Int, height: Int): Pair<Int, Int> {
    val ratio = ln(width.toDouble() / height)
    val candidates = (64 downTo 16).map { 256 / it to it } + (17..64).map { it to 256 / it }
    val (w, h) = candidates.minBy { (x, y) -> abs(ratio - ln(x.toDouble() / y)) }
    return w * 64 to h * 64
}
