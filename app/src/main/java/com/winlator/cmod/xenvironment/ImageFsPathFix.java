package com.winlator.cmod.xenvironment;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

// The bundled rootfs has the original package id baked into absolute paths of its text
// configs (Vulkan ICD, fontconfig, pulseaudio...). With another application id those paths
// do not exist, so they are rewritten after extraction. Compiled binaries are not touched.
final class ImageFsPathFix {
    private static final String ORIGINAL_ID = "com.winlator.cmod";
    private static final String[] DIRS = {"usr/etc", "usr/share/vulkan"};
    private static final long MAX_SIZE = 1L << 20;

    private ImageFsPathFix() {}

    static void apply(Context context, File rootDir) {
        String id = context.getPackageName();
        if (ORIGINAL_ID.equals(id)) return;

        String from = "/data/data/" + ORIGINAL_ID + "/files/imagefs";
        String to = "/data/data/" + id + "/files/imagefs";
        for (String dir : DIRS) rewrite(new File(rootDir, dir).toPath(), from, to);
    }

    private static void rewrite(Path path, String from, String to) {
        try {
            if (Files.isSymbolicLink(path)) return;
            if (Files.isDirectory(path)) {
                File[] children = path.toFile().listFiles();
                if (children != null) for (File child : children) rewrite(child.toPath(), from, to);
                return;
            }
            if (!Files.isRegularFile(path) || Files.size(path) > MAX_SIZE) return;

            byte[] data = Files.readAllBytes(path);
            for (byte b : data) if (b == 0) return;

            // ISO-8859-1 maps bytes one to one, so any encoding survives the round trip.
            String text = new String(data, StandardCharsets.ISO_8859_1);
            if (!text.contains(from)) return;
            Files.write(path, text.replace(from, to).getBytes(StandardCharsets.ISO_8859_1));
        }
        catch (IOException e) {
            e.printStackTrace();
        }
    }
}
