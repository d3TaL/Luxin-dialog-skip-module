package io.github.d3tal.luxin.dialogskip.shizuku;

oneway interface ITouchEventCallback {
    void onDeviceInfo(String devicePath, int minX, int maxX, int minY, int maxY);
    void onEventLine(String line);
    void onError(String message);
}
