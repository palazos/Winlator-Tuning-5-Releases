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

    /** Fallback when no modules are installed (legacy / empty spinner). */
    public static final String[] IDS = {TUNING, LSFG, WFG};
    public static final String[] LABELS = {"Tuning FG", "LSFG", "WFG"};

    private FrameGenEngine() {}

    public static String normalize(String engine) {
        if (LSFG.equals(engine) || WFG.equals(engine)) return engine;
        return TUNING;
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
        if (context == null) return indexOf(engine);
        return FgEngineRegistry.indexOf(context, engine);
    }

    public static String idAt(Context context, int index) {
        if (context == null) return idAt(index);
        return FgEngineRegistry.idAt(context, index);
    }

    public static String[] labels(Context context) {
        if (context == null) return LABELS;
        String[] installed = FgEngineRegistry.labels(context);
        return installed.length > 0 ? installed : LABELS;
    }

    /** A shortcut overrides its container. Resolves against installed modules when possible. */
    public static String of(Container container, Shortcut shortcut) {
        String containerEngine = container != null ? container.getExtra(KEY, TUNING) : TUNING;
        String engine = shortcut != null ? shortcut.getExtra(KEY, containerEngine) : containerEngine;
        return normalize(engine);
    }

    public static String of(Context context, Container container, Shortcut shortcut) {
        String raw = of(container, shortcut);
        if (context == null) return raw;
        return FgEngineRegistry.resolve(context, raw);
    }
}
