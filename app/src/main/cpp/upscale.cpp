#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <memory>
#include <net.h>
#include <gpu.h>

namespace {
struct Pixels {
    JNIEnv* env;
    jobject image;
    AndroidBitmapInfo info{};
    void* ptr = nullptr;

    Pixels(JNIEnv* e, jobject bitmap) : env(e), image(bitmap) {
        if (AndroidBitmap_getInfo(e, bitmap, &info) == 0 &&
            info.format == ANDROID_BITMAP_FORMAT_RGBA_8888)
            AndroidBitmap_lockPixels(e, bitmap, &ptr);
    }
    ~Pixels() { if (ptr) AndroidBitmap_unlockPixels(env, image); }
    unsigned char* row(int y) const {
        return static_cast<unsigned char*>(ptr) + y * info.stride;
    }
};

unsigned char channel(float value) {
    return (unsigned char)std::clamp(value * 255.f + .5f, 0.f, 255.f);
}

// Sample only the central rectangle of each 4x inference. Global coordinates
// keep fractional target scales aligned across all tile boundaries.
bool process(ncnn::Net& net, const Pixels& src, const Pixels& dst,
             int x, int y, int tile, bool alpha) {
    if (!src.ptr || !dst.ptr) return false;
    const int w = src.info.width, h = src.info.height;
    const int dw = dst.info.width, dh = dst.info.height;
    if (x < 0 || y < 0 || x >= w || y >= h || tile < 1 || tile > 512) return false;
    constexpr int pad = 20;
    const int endX = std::min(x + tile, w), endY = std::min(y + tile, h);
    const int left = std::max(0, x - pad), top = std::max(0, y - pad);
    const int tw = std::min(endX + pad, w) - left, th = std::min(endY + pad, h) - top;
    ncnn::Mat in(tw, th, 3);
    if (in.empty()) return false;
    for (int c = 0; c < 3; ++c) {
        float* plane = in.channel(c);
        for (int j = 0; j < th; ++j) {
            const auto* pixel = src.row(top + j) + 4 * left + (alpha ? 3 : c);
            for (int i = 0; i < tw; ++i) *plane++ = pixel[4*i] * (1.f/255.f);
        }
    }
    ncnn::Mat out;
    {
        auto ex = net.create_extractor();
        if (ex.input("data", in) != 0 || ex.extract("output", out) != 0) return false;
    }
    if (out.empty() || out.w != tw*4 || out.h != th*4 || out.c != 3 ||
        out.elemsize != 4 || out.elempack != 1) return false;
    const float *r = out.channel(0), *g = out.channel(1), *b = out.channel(2);
    const double sx = 4.0*w/dw, sy = 4.0*h/dh;
    const int x0 = std::lround(double(x)*dw/w), x1 = std::lround(double(endX)*dw/w);
    const int y0 = std::lround(double(y)*dh/h), y1 = std::lround(double(endY)*dh/h);
    for (int j = y0; j < y1; ++j) {
        auto* pixel = dst.row(j) + 4*x0;
        const double v0 = j*sy - top*4, v1 = (j+1)*sy - top*4;
        for (int i = x0; i < x1; ++i, pixel += 4) {
            const double u0 = i*sx - left*4, u1 = (i+1)*sx - left*4;
            float red = 0, green = 0, blue = 0;
            for (int v = std::max(0,int(v0)); v < std::min(double(out.h),v1); ++v) {
                const double wy = std::min(v1,v+1.0) - std::max(v0,double(v));
                for (int u = std::max(0,int(u0)); u < std::min(double(out.w),u1); ++u) {
                    const float weight = float(wy*(std::min(u1,u+1.0)-std::max(u0,double(u)))/(sx*sy));
                    const int k = v*out.w+u;
                    red += r[k]*weight;
                    green += g[k]*weight;
                    blue += b[k]*weight;
                }
            }
            if (!std::isfinite(red+green+blue)) return false;
            if (alpha) {
                pixel[3] = (299*channel(red) + 587*channel(green) + 114*channel(blue) + 500)/1000;
            } else {
                pixel[0] = channel(red);
                pixel[1] = channel(green);
                pixel[2] = channel(blue);
                pixel[3] = 255;
            }
        }
    }
    return true;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sonneto_naitoolandroid_NativeSr_open(JNIEnv* env, jobject, jobject assets, jboolean fast, jboolean gpu) {
    // LocalModels serializes all NCNN inference. No other net can own this device.
    struct Cleanup {
        bool pending;
        ~Cleanup() { if (pending) ncnn::destroy_gpu_instance(); }
    } cleanup{bool(gpu)};
    try {
        auto* mgr = AAssetManager_fromJava(env, assets);
        if (!mgr || (gpu && ncnn::get_gpu_count() == 0)) return 0;
        auto net = std::make_unique<ncnn::Net>();
        net->opt.num_threads = 4;
        net->opt.use_vulkan_compute = gpu;
        net->opt.use_fp16_arithmetic = false;
        net->opt.use_fp16_storage = gpu;
        if (gpu) net->set_vulkan_device(ncnn::get_default_gpu_index());
        if (net->load_param(mgr, fast ? "upscale/animev3.param" : "upscale/anime6b.param") ||
            net->load_model(mgr, fast ? "upscale/animev3.bin" : "upscale/anime6b.bin")) return 0;
        cleanup.pending = false;
        return reinterpret_cast<jlong>(net.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sonneto_naitoolandroid_NativeSr_transparent(JNIEnv* env, jobject, jobject image) {
    Pixels src(env, image);
    if (!src.ptr) return false;
    for (unsigned y = 0; y < src.info.height; ++y) {
        const auto* p = src.row(y) + 3;
        for (unsigned x = 0; x < src.info.width; ++x) if (p[x*4] <= 253) return true;
    }
    return false;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sonneto_naitoolandroid_NativeSr_tile(JNIEnv* env, jobject, jlong handle, jobject source, jobject dest,
    jint x, jint y, jint size, jboolean alpha) {
    try {
        Pixels src(env, source), dst(env, dest);
        return handle && process(*reinterpret_cast<ncnn::Net*>(handle), src, dst, x, y, size, alpha);
    } catch (...) { return false; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_sonneto_naitoolandroid_NativeSr_close(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<ncnn::Net*>(handle);
    // NCNN keeps a pool of intermediate Vulkan buffers beyond the lifetime of Net.
    ncnn::destroy_gpu_instance();
}
