package org.deskbaton.clipboardprobe;

interface ITrial {
    void destroy() = 16777114;
    String watch(String token) = 1;
    void begin(int step) = 2;
    String report(long started) = 3;
    void stop() = 4;
}
