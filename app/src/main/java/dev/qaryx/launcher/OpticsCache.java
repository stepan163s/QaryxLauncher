package dev.qaryx.launcher;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Disk cache of geometric lens coefficients. Contains no wallpaper or rendered UI pixels. */
final class OpticsCache {
    private static final String VERSION = "dock-optics-v1";

    private OpticsCache() { }

    static File file(File directory, int width, int height, int screenHeight, float density) {
        return new File(directory, VERSION + "-" + width + "-" + height + "-" + screenHeight
                + "-" + Float.floatToIntBits(density) + ".gz");
    }

    static boolean load(File file, ByteBuffer shift, ByteBuffer light) {
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new FileInputStream(file)))) {
            read(input, shift);
            read(input, light);
            return input.read() == -1;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private static void read(DataInputStream input, ByteBuffer destination) throws IOException {
        byte[] chunk = new byte[16 * 1024];
        while (destination.hasRemaining()) {
            int size = Math.min(chunk.length, destination.remaining());
            input.readFully(chunk, 0, size);
            destination.put(chunk, 0, size);
        }
        destination.flip();
    }

    static synchronized void save(File file, ByteBuffer shift, ByteBuffer light) {
        // Keep the most recent display profile. A temporary file makes interrupted writes harmless.
        File temporary = new File(file.getParentFile(), VERSION + ".tmp");
        try {
            try (GZIPOutputStream output = new GZIPOutputStream(new FileOutputStream(temporary))) {
                write(output, shift);
                write(output, light);
            }
            if (temporary.renameTo(file)) {
                File[] stale = file.getParentFile().listFiles((dir, name) ->
                        name.startsWith(VERSION + "-") && !name.equals(file.getName()));
                if (stale != null) for (File old : stale) old.delete();
            }
        } catch (IOException ignored) {
            // The maps already exist in GPU memory.
        } finally {
            temporary.delete();
        }
    }

    private static void write(GZIPOutputStream output, ByteBuffer source) throws IOException {
        byte[] chunk = new byte[16 * 1024];
        while (source.hasRemaining()) {
            int size = Math.min(chunk.length, source.remaining());
            source.get(chunk, 0, size);
            output.write(chunk, 0, size);
        }
    }
}
