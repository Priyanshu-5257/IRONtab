package com.irontab.browser.engine;

import android.os.ParcelFileDescriptor;

interface IEngineInterface {
    void startEngine(String url, in ParcelFileDescriptor pixelFd, in ParcelFileDescriptor netFd);
}
