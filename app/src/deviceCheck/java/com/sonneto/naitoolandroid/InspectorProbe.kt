package com.sonneto.naitoolandroid

import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source
import java.io.File
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

internal suspend fun checkInspector(app: OfflineApp,mode: String) {
    val vm=app.studio
    while (!vm.ready) delay(50)
    val inspector=vm.inspector
    val png=File(app.cacheDir,"shape.png")
    val bmp=Bitmap.createBitmap(448,448,Bitmap.Config.ARGB_8888)
    bmp.eraseColor(Color.rgb(40,120,212))
    Canvas(bmp).drawRect(160f,160f,288f,288f,Paint().apply { color=Color.WHITE })
    if (mode=="metadata") {
        val params=Options(positive="blue sky, clouds",negative="blurry",seed="3917291234",steps=24,
            roles=listOf(Role("pilot","hat",true,30,50)),variety=true)
        val comment=params.payload()["parameters"].asJsonObject.apply { addProperty("prompt",params.positive) }
        val data=json.toJson(mapOf("Comment" to comment.toString(),"Source" to "NovelAI Diffusion V5 Full","Software" to "NovelAI"))
        val body=ByteArrayOutputStream().also { GZIPOutputStream(it).use { out -> out.write(data.toByteArray()) } }.toByteArray()
        val bits=ByteArrayOutputStream().also {
            DataOutputStream(it).use { out ->
                out.writeBytes("stealth_pngcomp")
                out.writeInt(body.size*8)
                out.write(body)
            }
        }.toByteArray()
        repeat(bits.size*8) {
            val x=it/448
            val y=it%448
            val bit=(bits[it/8].toInt() ushr (7-it%8)) and 1
            bmp.setPixel(x,y,(bmp.getPixel(x,y) and 0xfeffffff.toInt()) or (bit shl 24))
        }
    }
    png.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG,100,it) }
    bmp.recycle()
    inspector.open(png)
    while (inspector.busy) delay(50)
    val picture=checkNotNull(inspector.image)
    if (mode=="metadata") {
        val data=checkNotNull(picture.info)
        val result=data.apply(Options(),data.parts,false,false)
        check(result.seed=="3917291234" && result.roles.single().x==30 && result.variety && result.steps==24)
        val clean=File(app.cacheDir,"clean.png")
        val decoded=decodeSource(png,true)
        clearHiddenParameters(decoded)
        clean.outputStream().use { decoded.compress(Bitmap.CompressFormat.PNG,100,it) }
        decoded.recycle()
        check(inspectMetadata(clean).info==null && inspectMetadata(png).info!=null)
        Log.i("NaiInspect","verified clean PNG and unchanged original")
        return
    }
    check(picture.info==null)
    if (mode.startsWith("pixai")) {
        val gpu=!mode.contains("Cpu")
        vm.preferences.taggerBackend(gpu)
        val keep=mode.contains("Keep")
        vm.preferences.autoUnload(!keep)
        inspector.models.useLocal()
        check(inspector.models.localAvailable)
        repeat(if (keep) 2 else 1) {
            val start=System.currentTimeMillis()
            inspector.runTagger()
            withTimeout(120000) { while (inspector.busy) delay(100) }
            check(inspector.error.isEmpty()) { inspector.error }
            val top=checkNotNull(inspector.predictions)
            Log.i("NaiInspect","backend=${inspector.backend} ms=${System.currentTimeMillis()-start} p="+top.take(3).map { it.tag.name to it.score })
            check(inspector.backend==if (gpu) "GPU · OpenCL" else "CPU")
            check(top.size==13461 && top[0].tag.name=="blue_theme" && kotlin.math.abs(top[0].score-.99695325f)<.0001f)
            check(top[1].tag.name=="blue_background" && kotlin.math.abs(top[1].score-.9896865f)<.0001f)
            delay(1200)
        }
        if (keep && !mode.contains("Hold")) {
            vm.preferences.autoUnload(true)
            delay(1600)
        }
        return
    }
    val root=File(app.cacheDir,"testfolder/$PIXAI_ID").apply { mkdirs() }
    val tree=DocumentsContract.buildTreeDocumentUri(app.packageName+".testfolder",root.name)
    app.grantUriPermission(app.packageName,tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    if (!File(root,pixaiGraph.name).exists()) {
        val source=File(app.getExternalFilesDir(null),"fixture")
        val offset=1048576
        File(root,"nai-pixai-v09-model.onnx.part").outputStream().use { out ->
            File(source,pixaiGraph.name).inputStream().use { out.write(it.readNBytes(offset)) }
        }
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            val file=File(source,req.url.pathSegments.last())
            val from=if (file.name=="model.onnx") offset.toLong() else 0L
            if (from!=0L) check(req.header("Range")=="bytes=$from-")
            val stream=file.inputStream()
            stream.channel.position(from)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("offline")
                .code(if (from==0L) 200 else 206)
                .header("Content-Range","bytes $from-${file.length()-1}/${file.length()}")
                .body(stream.source().buffer().asResponseBody(null,file.length()-from)).build()
        }.build()
        val model=PixaiFiles(app,CoroutineScope(Dispatchers.Main),client)
        model.configure(tree,true)
        withTimeout(120000) { while (model.busy) delay(100) }
        check(model.tree==tree) { model.error }
        Log.i("NaiInspect","resumed download, verified both files, activated directory")
    }
    inspector.models.configure(tree,false)
    withTimeout(90000) { while (inspector.models.busy) delay(100) }
    check(inspector.models.tree==tree && inspector.models.error.isEmpty()) { inspector.models.error }
    Log.i("NaiInspect","external folder verified")
    val start=System.currentTimeMillis()
    inspector.runTagger()
    var last=""
    withTimeout(150000) {
        while (inspector.busy) {
            if (last!=inspector.status) {
                last=inspector.status
                Log.i("NaiInspect",last)
            }
            delay(100)
        }
    }
    val top=checkNotNull(inspector.predictions) { inspector.error }
    Log.i("NaiInspect","elapsed=${System.currentTimeMillis()-start} ms; top="+top.take(3).map { it.tag.name to it.score })
    check(top.size==13461 && top[0].tag.name=="blue_theme" && kotlin.math.abs(top[0].score-.99695325f)<.002f)
    check(top[1].tag.name=="blue_background" && kotlin.math.abs(top[1].score-.9896865f)<.002f)
}
