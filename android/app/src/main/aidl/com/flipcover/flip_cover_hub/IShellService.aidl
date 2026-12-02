package com.flipcover.flip_cover_hub;

import android.os.ParcelFileDescriptor;

interface IShellService {
    void destroy() = 16777114;
    String exec(String command) = 1;
    String installApk(in ParcelFileDescriptor pfd, long size) = 2;
}
