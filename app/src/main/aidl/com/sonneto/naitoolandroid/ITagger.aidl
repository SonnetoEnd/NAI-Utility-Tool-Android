package com.sonneto.naitoolandroid;
import android.os.ParcelFileDescriptor;
import com.sonneto.naitoolandroid.IOnnxProgress;

// Only the verified, already-open model descriptor crosses the process boundary.
interface ITagger {
    float[] classify(in ParcelFileDescriptor model, String image, boolean gpu, boolean retain);
    float[] classifyExternal(in ParcelFileDescriptor model, String signature, String image, int count, boolean retain);
    int upscaleExternal(in ParcelFileDescriptor model, String signature, String image, String output,
                        int width, int height, boolean retain, IOnnxProgress progress);
    void releaseModel();
}
