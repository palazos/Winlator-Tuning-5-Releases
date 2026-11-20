package com.winlator.cmod.widget;

import android.content.Context;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.modules.FgEngineRegistry;

/** Frame generation engines a game can pick. Only one runs at a time. */
public final class FrameGenEngine {
    public static final String KEY = "frameGenEngine";
    public static final String TUNING = "tuning";
    public static final String LSFG = "lsfg";
    public static final String WFG = "wfg";
    /** No Frame Gen module installed. */
    public static final String NONE = "";

    public static final String[] IDS = {TUNING, LSFG, WFG};
    public static final String[] LABELS = {"Tuning FG", "LSFG", "WFG"};

    private FrameGenEngine() {}

    public static String normalize(String engine) {
        if (engine == null || engine.isEmpty()) return NONE;
        if (LSFG.equals(engine) || WFG.equals(engine) || TUNING.equals(engine)) return engine;
        return TUNING;
    }

    public static boolean isAvailable(Context context, String engine) {
        if (context == null) return false;
        String id = normalize(engine);
        if (id.isEmpty()) return false;
        return FgEngineRegistry.isInstalled(context, id);
    }

    public static boolean anyInstalled(Context context) {
        return context != null && FgEngineRegistry.anyInstalled(context);
    }

    public static int indexOf(String engine) {
        String id = normalize(engine);
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return 0;
    }

    public static String idAt(int index) {
        return index >= 0 && index < IDS.length ? IDS[index] : TUNING;
    }

    public static int indexOf(Context context, String engine) {
        if (context == null) return -1;
        return FgEngineRegistry.indexOf(context, engine);
    }

    public static String idAt(Context context, int index) {
        if (context == null) return NONE;
        return FgEngineRegistry.idAt(context, index);
    }

    /** Only labels for modules installed on this device. Empty when none. */
    public static String[] labels(Context context) {
        if (context == null) return new String[0];
        return FgEngineRegistry.labels(context);
    }

    /** Raw extra without checking install state. */
    public static String of(Container container, Shortcut shortcut) {
        String containerEngine = container != null ? container.getExtra(KEY, TUNING) : TUNING;
        String engine = shortcut != null ? shortcut.getExtra(KEY, containerEngine) : containerEngine;
        return normalize(engine);
    }

    /** Engine to use now: installed module only; otherwise {@link #NONE}. */
    public static String of(Context context, Container container, Shortcut shortcut) {
        if (context == null) return NONE;
        return FgEngineRegistry.resolve(context, of(container, shortcut));
    }
}
