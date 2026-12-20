package com.shigarui.sorted.shizuku;

import android.os.ParcelFileDescriptor;

interface IShizukuFileService {
    void destroy() = 16777114;

    ParcelFileDescriptor listDir(String path) = 1;
    boolean exists(String path) = 2;
    boolean mkdir(String path) = 3;
    boolean createFile(String path) = 4;
    boolean renamePath(String srcPath, String dstPath) = 5;
    boolean deletePath(String path) = 6;
    boolean copyPath(String srcPath, String dstPath, boolean overwrite) = 7;
    boolean movePath(String srcPath, String dstPath, boolean overwrite) = 8;
    ParcelFileDescriptor openFile(String path, String mode) = 9;
    String statSummary(String path) = 10;
    ParcelFileDescriptor searchDir(String rootPath, String query, int maxResults) = 11;
    boolean isDirectory(String path) = 12;
    long fileLength(String path) = 13;
}
