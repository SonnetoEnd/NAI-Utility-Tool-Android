package com.sonneto.naitoolandroid

import android.graphics.*
import android.util.Log
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

internal suspend fun checkUpscale(vm: Studio) {
    val w = 217
    val h = 145
    val bmp = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(0f,0f,0f,135f,0xff5b55bf.toInt(),0xffffb895.toInt(),Shader.TileMode.CLAMP)
    canvas.drawRoundRect(6f,6f,211f,139f,26f,26f,p)
    p.shader = null
    p.color = 0xffffeca9.toInt()
    canvas.drawCircle(138f,61f,31f,p)
    p.color = 0xff3d346f.toInt()
    canvas.drawPath(Path().apply {
        moveTo(9f,110f); lineTo(67f,55f); lineTo(115f,105f)
        lineTo(156f,78f); lineTo(209f,112f); lineTo(190f,134f); lineTo(31f,134f); close()
    },p)
    p.color = Color.WHITE
    for (x in 24..192 step 23) canvas.drawCircle(x.toFloat(),(x%17+20).toFloat(),1.4f,p)
    val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
    val record = vm.library.save(png,Options(positive="test",width=w,height=h))
    val sr = vm.upscale
    sr.open(vm.library.image(record))
    withTimeout(10000) { while (sr.loading) delay(100) }
    check(sr.input?.size == SrSize(w,h))
    sr.official = false
    val report = mutableListOf<String>()
    vm.preferences.autoUnload(false)
    for ((fast,cpu,scale) in listOf(Triple(true,false,17),Triple(false,false,40),Triple(true,true,20))) {
        sr.fast = fast
        sr.cpu = cpu
        sr.scale = scale
        val previous = sr.result
        val start = System.currentTimeMillis()
        vm.startUpscale()
        withTimeout(90000) { while (vm.working) delay(100) }
        val result = requireNotNull(sr.result) { sr.message }
        check(result != previous && result.size == SrSize(w,h).scaled(scale)) { sr.message }
        check(LocalModels.hasRetainedUpscaler()==!vm.preferences.unloadModels)
        val image = BitmapFactory.decodeFile(result.file.absolutePath)
        val center = image.getPixel(image.width*138/w,image.height*61/h)
        check(Color.alpha(image.getPixel(0,0)) < 25 && Color.alpha(center) > 230)
        check(Color.red(center) > 180 && Color.green(center) > 150)
        report.add("${sr.message} ${System.currentTimeMillis()-start}ms ${result.file.length()} bytes")
        Log.i("NaiSr",report.last())
        image.recycle()
        if (!cpu && !fast) {
            vm.preferences.autoUnload(true)
            withTimeout(5000) { while (LocalModels.hasRetainedUpscaler()) delay(50) }
            Log.i("NaiSr","Retained models released by settings")
        }
    }
    val before = sr.result
    vm.startUpscale()
    sr.cancel()
    withTimeout(15000) { while (vm.working) delay(100) }
    check(sr.result == before && sr.message == "超分已取消")
    sr.cpu = false
    sr.fast = false
    sr.rememberOptions()
    sr.visible = false
    Log.i("NaiSr","Verified RGBA, cancellation and $report")
}

internal suspend fun checkLargeUpscale(vm: Studio, cache: java.io.File) {
    val original = requireNotNull(vm.library.load().firstOrNull { it.options.positive == "test" })
    val bitmap = BitmapFactory.decodeFile(vm.library.image(original).absolutePath)
    val large = Bitmap.createBitmap(832,1216, Bitmap.Config.ARGB_8888)
    Canvas(large).apply {
        drawColor(0xfff5f2de.toInt())
        drawBitmap(bitmap,null,Rect(0,330,832,886),Paint(Paint.FILTER_BITMAP_FLAG))
    }
    val src = java.io.File(cache,"large.png")
    src.outputStream().use { large.compress(Bitmap.CompressFormat.PNG,100,it) }
    large.recycle()
    val sr = vm.upscale
    sr.open(src)
    while (sr.loading) delay(100)
    check(sr.input?.size == SrSize(832,1216))
    sr.official = false
    sr.fast = true
    sr.cpu = false
    sr.scale = 40
    val exported = java.io.File(cache,"saved.png")
    vm.startUpscale()
    withTimeout(180000) {
        while (vm.working) { delay(500); Log.i("NaiSr",sr.message) }
    }
    check(sr.result?.size == SrSize(3328,4864)) { sr.message }
    sr.export(android.net.Uri.fromFile(exported))
    while (sr.loading) delay(100)
    check(exported.readBytes().contentEquals(sr.result!!.file.readBytes()))
    val output = BitmapFactory.decodeFile(exported.absolutePath)
    check(output.width == 3328 && output.height == 4864)
    check(Color.red(output.getPixel(1664,200)) > 210)
    check(Color.blue(output.getPixel(1664,3200)) > Color.red(output.getPixel(1664,3200)))
    Log.i("NaiSr","832x1216 => 3328x4864 exported ${exported.length()} bytes")
    sr.visible = false
}
