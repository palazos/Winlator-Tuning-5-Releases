package com.winlator.cmod.xserver;

/** Compile-only mirror of the host ScreenInfo (fields are short, not int). */
public class ScreenInfo {
    public final short width;
    public final short height;

    public ScreenInfo(int width, int height) {
        this.width = (short) width;
        this.height = (short) height;
    }
}
