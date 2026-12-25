package com.sonneto.naitoolandroid;
import android.os.ParcelFileDescriptor;

// Only the verified, already-open model descriptor crosses the process boundary.
interface ITagger {
    float[] classify(in ParcelFileDescriptor model, String image, boolean gpu, boolean retain);
    void releaseModel();
}
