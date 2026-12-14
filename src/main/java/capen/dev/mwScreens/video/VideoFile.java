package capen.dev.mwScreens.video;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * A pre-converted video: every frame is stored as map palette indices (1 byte per pixel), deflate-compressed.
 * <pre>
 * header : int magic "DHSV", int version, int width, int height, int fps
 * frames : repeated [int compressedLength][compressed bytes]   (until end of file)
 * </pre>
 * Frames are read from disk on demand, so long videos don't sit in memory. {@link #readFrame} is thread-safe.
 */
public final class VideoFile implements Closeable {

    public static final String EXTENSION = ".dhsv";

    private static final int MAGIC = 0x44485356; // "DHSV"
    private static final int VERSION = 1;
    private static final int HEADER_BYTES = 20;

    private final FileChannel channel;
    private final int width;
    private final int height;
    private final int fps;
    private final long[] offsets;
    private final int[] lengths;

    private VideoFile(FileChannel channel, int width, int height, int fps, long[] offsets, int[] lengths) {
        this.channel = channel;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.offsets = offsets;
        this.lengths = lengths;
    }

    public static VideoFile open(Path path) throws IOException {
        FileChannel ch = FileChannel.open(path, StandardOpenOption.READ);
        try {
            ByteBuffer head = readFully(ch, 0, HEADER_BYTES);
            if (head.getInt() != MAGIC) {
                throw new IOException("Not a DHSV video: " + path.getFileName());
            }
            int version = head.getInt();
            if (version != VERSION) {
                throw new IOException("Unsupported DHSV version " + version);
            }
            int w = head.getInt();
            int h = head.getInt();
            int fps = head.getInt();
            if (w <= 0 || h <= 0 || fps <= 0) {
                throw new IOException("Corrupt DHSV header");
            }

            long size = ch.size();
            long pos = HEADER_BYTES;
            long[] offsets = new long[256];
            int[] lengths = new int[256];
            int count = 0;
            while (pos + 4 <= size) {
                int len = readFully(ch, pos, 4).getInt();
                if (len < 0 || pos + 4 + len > size) {
                    break; // truncated last frame (e.g. conversion was interrupted)
                }
                if (count == offsets.length) {
                    offsets = Arrays.copyOf(offsets, count * 2);
                    lengths = Arrays.copyOf(lengths, count * 2);
                }
                offsets[count] = pos + 4;
                lengths[count] = len;
                count++;
                pos += 4L + len;
            }
            return new VideoFile(ch, w, h, fps, Arrays.copyOf(offsets, count), Arrays.copyOf(lengths, count));
        } catch (IOException | RuntimeException e) {
            ch.close();
            throw e;
        }
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int fps() {
        return fps;
    }

    public int frameCount() {
        return offsets.length;
    }

    public double durationSeconds() {
        return (double) frameCount() / fps;
    }

    /** Decodes one frame into width*height palette indices. */
    public byte[] readFrame(int index) throws IOException {
        int len = lengths[index];
        ByteBuffer comp = readFully(channel, offsets[index], len);
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(comp.array(), 0, len);
            byte[] out = new byte[width * height];
            int n = 0;
            while (n < out.length) {
                int r = inflater.inflate(out, n, out.length - n);
                if (r == 0 && (inflater.finished() || inflater.needsInput())) {
                    break;
                }
                n += r;
            }
            if (n != out.length) {
                throw new IOException("Corrupt frame " + index);
            }
            return out;
        } catch (DataFormatException e) {
            throw new IOException("Corrupt frame " + index, e);
        } finally {
            inflater.end();
        }
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    private static ByteBuffer readFully(FileChannel ch, long pos, int n) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(n);
        while (b.hasRemaining()) {
            if (ch.read(b, pos + b.position()) < 0) {
                throw new EOFException();
            }
        }
        b.flip();
        return b;
    }

    /** Writes a .dhsv file frame by frame. */
    public static final class Writer implements Closeable {
        private final DataOutputStream out;
        private final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final byte[] chunk = new byte[64 * 1024];
        private final int frameSize;

        private Writer(DataOutputStream out, int frameSize) {
            this.out = out;
            this.frameSize = frameSize;
        }

        public static Writer create(Path path, int width, int height, int fps) throws IOException {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path), 1 << 16));
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(width);
            out.writeInt(height);
            out.writeInt(fps);
            return new Writer(out, width * height);
        }

        public void writeFrame(byte[] indices) throws IOException {
            if (indices.length != frameSize) {
                throw new IllegalArgumentException("Frame is " + indices.length + " bytes, expected " + frameSize);
            }
            deflater.reset();
            deflater.setInput(indices);
            deflater.finish();
            buffer.reset();
            while (!deflater.finished()) {
                int n = deflater.deflate(chunk);
                buffer.write(chunk, 0, n);
            }
            out.writeInt(buffer.size());
            buffer.writeTo(out);
        }

        @Override
        public void close() throws IOException {
            deflater.end();
            out.close();
        }
    }
}
