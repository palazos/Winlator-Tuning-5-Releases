package com.winlator.cmod.xserver;

import com.winlator.cmod.winhandler.WinHandler;

public class XServer {
    public ScreenInfo screenInfo = new ScreenInfo(1280, 720);

    public boolean isMouseDisabled() { return false; }
    public boolean isRelativeMouseMovement() { return false; }
    public void injectPointerMove(int x, int y) {}
    public void injectPointerButtonPress(Pointer.Button button) {}
    public void injectPointerButtonRelease(Pointer.Button button) {}
    public WinHandler getWinHandler() { return null; }
}
