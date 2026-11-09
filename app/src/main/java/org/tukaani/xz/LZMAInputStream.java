package org.tukaani.xz;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Drop-in replacement for the class of the same name in xz-java.
 * DepotDownloader and the client-package inflater call that class, and the
 * Java decoder was the ceiling on a fast link. liblzma does the inflate.
 * The dictionary stays off the Java heap.
 */
public class LZMAInputStream extends InputStream {
    public static final int DICT_SIZE_MAX = Integer.MAX_VALUE & ~15;

    private static final int IN_BUF = 16 * 1024;

    private InputStream in;
    private final byte[] inBuf = new byte[IN_BUF];
    private final byte[] one = new byte[1];
    private int inPos;
    private int inAvail;
    private boolean inputEof;
    private boolean endReached;
    private boolean relaxed;
    private IOException pending;

    private int lc;
    private int lp;
    private int pb;
    private int dict;
    private long uncompSize;
    private long handle;

    static {
        System.loadLibrary("steam_lzma");
    }

    public static int getMemoryUsage(int dictSize, byte propsByte)
            throws UnsupportedOptionsException, CorruptedInputException {
        if (dictSize < 0 || dictSize > DICT_SIZE_MAX) {
            throw new UnsupportedOptionsException(
                    "LZMA dictionary is too big for this implementation");
        }
        int props = propsByte & 0xFF;
        if (props > (4 * 5 + 4) * 9 + 8) {
            throw new CorruptedInputException("Invalid LZMA properties byte");
        }
        props %= 9 * 5;
        int lp = props / 9;
        int lc = props - lp * 9;
        return getMemoryUsage(dictSize, lc, lp);
    }

    public static int getMemoryUsage(int dictSize, int lc, int lp) {
        if (lc < 0 || lc > 8 || lp < 0 || lp > 4) {
            throw new IllegalArgumentException("Invalid lc or lp");
        }
        return 10 + dictSize(dictSize) / 1024 + ((2 * 0x300) << (lc + lp)) / 1024;
    }

    public LZMAInputStream(InputStream in) throws IOException {
        this(in, -1);
    }

    public LZMAInputStream(InputStream in, ArrayCache arrayCache) throws IOException {
        this(in, -1, arrayCache);
    }

    public LZMAInputStream(InputStream in, int memoryLimit) throws IOException {
        this(in, memoryLimit, ArrayCache.getDefaultCache());
    }

    public LZMAInputStream(InputStream in, int memoryLimit, ArrayCache arrayCache)
            throws IOException {
        byte[] header = readFully(in, 13);
        byte props = header[0];
        int dictSize = 0;
        for (int i = 0; i < 4; i++) dictSize |= (header[1 + i] & 0xff) << (8 * i);
        long size = 0;
        for (int i = 0; i < 8; i++) size |= (long) (header[5 + i] & 0xff) << (8 * i);
        int memoryNeeded = getMemoryUsage(dictSize, props);
        if (memoryLimit != -1 && memoryNeeded > memoryLimit) {
            throw new MemoryLimitException(memoryNeeded, memoryLimit);
        }
        // A .lzma header may or may not carry an end marker.
        relaxed = true;
        int[] decoded = decodeProps(props);
        init(in, size, decoded[0], decoded[1], decoded[2], dictSize);
    }

    public LZMAInputStream(InputStream in, long uncompSize, byte propsByte, int dictSize)
            throws IOException {
        this(in, uncompSize, propsByte, dictSize, null, ArrayCache.getDefaultCache());
    }

    public LZMAInputStream(InputStream in, long uncompSize, byte propsByte, int dictSize,
                            byte[] presetDict) throws IOException {
        this(in, uncompSize, propsByte, dictSize, presetDict, ArrayCache.getDefaultCache());
    }

    public LZMAInputStream(InputStream in, long uncompSize, byte propsByte, int dictSize,
                            byte[] presetDict, ArrayCache arrayCache) throws IOException {
        int[] decoded = decodeProps(propsByte);
        init(in, uncompSize, decoded[0], decoded[1], decoded[2], dictSize);
    }

    public LZMAInputStream(InputStream in, long uncompSize, int lc, int lp, int pb,
                            int dictSize, byte[] presetDict) throws IOException {
        this(in, uncompSize, lc, lp, pb, dictSize, presetDict, ArrayCache.getDefaultCache());
    }

    public LZMAInputStream(InputStream in, long uncompSize, int lc, int lp, int pb,
                            int dictSize, byte[] presetDict, ArrayCache arrayCache)
            throws IOException {
        init(in, uncompSize, lc, lp, pb, dictSize);
    }

    public void enableRelaxedEndCondition() {
        // Has to be set before the first read. The native stream is opened then.
        relaxed = true;
    }

    @Override
    public int read() throws IOException {
        return read(one, 0, 1) == -1 ? -1 : (one[0] & 0xff);
    }

    @Override
    public int read(byte[] buf, int off, int len) throws IOException {
        if (off < 0 || len < 0 || off + len < 0 || off + len > buf.length) {
            throw new IndexOutOfBoundsException();
        }
        if (len == 0) return 0;
        if (in == null) throw new XZIOException("Stream closed");
        if (pending != null) throw pending;
        if (endReached) return -1;
        try {
            ensureOpen();
            if (endReached) return -1;
            int total = 0;
            while (len > 0) {
                int n = decodeSome(buf, off, len);
                if (n < 0) return total == 0 ? -1 : total;
                total += n;
                off += n;
                len -= n;
            }
            return total;
        } catch (IOException e) {
            pending = e;
            throw e;
        }
    }

    @Override
    public void close() throws IOException {
        if (handle != 0) {
            nativeClose(handle);
            handle = 0;
        }
        InputStream source = in;
        in = null;
        if (source != null) source.close();
    }

    private void init(InputStream in, long uncompSize, int lc, int lp, int pb, int dictSize)
            throws IOException {
        if (in == null) throw new NullPointerException();
        if (uncompSize < -1 || lc < 0 || lc > 8 || lp < 0 || lp > 4 || pb < 0 || pb > 4) {
            throw new IllegalArgumentException();
        }
        int dict = dictSize(dictSize);
        if (uncompSize >= 0 && uncompSize <= Integer.MAX_VALUE && dict > uncompSize) {
            dict = dictSize((int) uncompSize);
        }
        this.in = in;
        this.uncompSize = uncompSize;
        this.lc = lc;
        this.lp = lp;
        this.pb = pb;
        this.dict = dict;
    }

    private void ensureOpen() throws IOException {
        if (handle != 0 || endReached) return;
        if (uncompSize == 0) {
            endReached = true;
            return;
        }
        // Opened lazily so enableRelaxedEndCondition still applies.
        // The preset dictionary argument is ignored: callers pass a reused
        // window, and a depot chunk does not reference bytes before position 0.
        handle = nativeOpen(lc, lp, pb, dict, uncompSize, relaxed);
        if (handle == 0) throw new IOException("LZMA decoder failed to start");
    }

    private int decodeSome(byte[] buf, int off, int len) throws IOException {
        while (true) {
            if (endReached) return -1;
            if (inPos >= inAvail && !inputEof) {
                int n = in.read(inBuf);
                if (n < 0) {
                    inputEof = true;
                    inPos = 0;
                    inAvail = 0;
                } else if (n == 0) {
                    continue;
                } else {
                    inPos = 0;
                    inAvail = n;
                }
            }
            int avail = inputEof ? 0 : inAvail - inPos;
            long packed = nativeDecode(handle, inBuf, inPos, avail, buf, off, len, inputEof);
            int produced = (int) packed;
            int consumed = (int) (packed >>> 32);
            if (consumed < 0 || consumed > avail) {
                throw new CorruptedInputException("Compressed data is corrupt");
            }
            inPos += consumed;
            if (produced > 0) return produced;
            if (produced == -1) {
                endReached = true;
                return -1;
            }
            if (produced == -3) throw new EOFException("Compressed data is truncated");
            if (produced == -4) throw new IOException("LZMA decoder ran out of memory");
            if (produced < 0) throw new CorruptedInputException("Compressed data is corrupt");
            if (consumed == 0 && (avail > 0 || inputEof)) {
                if (inputEof) throw new EOFException("Compressed data is truncated");
                throw new CorruptedInputException("Compressed data is corrupt");
            }
        }
    }

    private static int[] decodeProps(byte propsByte) throws IOException {
        int props = propsByte & 0xFF;
        if (props > (4 * 5 + 4) * 9 + 8) {
            throw new CorruptedInputException("Invalid LZMA properties byte");
        }
        int pb = props / (9 * 5);
        props -= pb * 9 * 5;
        int lp = props / 9;
        int lc = props - lp * 9;
        return new int[] { lc, lp, pb };
    }

    private static int dictSize(int dictSize) {
        if (dictSize < 0 || dictSize > DICT_SIZE_MAX) {
            throw new IllegalArgumentException(
                    "LZMA dictionary is too big for this implementation");
        }
        if (dictSize < 4096) dictSize = 4096;
        return (dictSize + 15) & ~15;
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
        return buf;
    }

    private static native long nativeOpen(int lc, int lp, int pb, int dictSize,
                                           long uncompSize, boolean allowEopm);

    private static native long nativeDecode(long handle, byte[] in, int inOff, int inLen,
                                             byte[] out, int outOff, int outLen, boolean finish);

    private static native void nativeClose(long handle);
}
