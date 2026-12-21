package io.github.d3tal.luxin.dialogskip.shizuku;

import io.github.d3tal.luxin.dialogskip.shizuku.ITouchEventCallback;

interface ITouchRecorderService {
    void destroy() = 16777114;
    void startRecording(ITouchEventCallback callback) = 1;
    void stopRecording() = 2;
    String pingInfo() = 3;
}
