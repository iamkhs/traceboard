package io.github.iamkhs.traceboard.logging;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Bounded reverse-tail and gzip file reader for Traceboard log files.
 */
public class LogTailReader {

    public static final int DEFAULT_TAIL_MAX_BYTES = 4 * 1024 * 1024;
    private static final int TAIL_CHUNK_SIZE = 65_536;

    public List<String> readTailLines(Path file, int maxLines) {
        return readTailLines(file, maxLines, DEFAULT_TAIL_MAX_BYTES);
    }

    public List<String> readTailLines(Path file, int maxLines, int maxBytes) {
        if (file == null || maxLines <= 0 || maxBytes <= 0 || !Files.isRegularFile(file)) {
            return List.of();
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long fileLength = raf.length();
            if (fileLength == 0L) {
                return List.of();
            }
            long minOffset = Math.max(0L, fileLength - maxBytes);
            long pos = fileLength;
            int newlineCount = 0;
            boolean skippedTrailingNewline = false;
            List<byte[]> chunks = new ArrayList<>();
            long totalRead = 0L;

            while (pos > minOffset && newlineCount <= maxLines) {
                int toRead = (int) Math.min(TAIL_CHUNK_SIZE, pos - minOffset);
                pos -= toRead;
                raf.seek(pos);
                byte[] buf = new byte[toRead];
                raf.readFully(buf);
                chunks.add(buf);
                totalRead += toRead;

                for (int i = buf.length - 1; i >= 0; i--) {
                    if (buf[i] == '\n') {
                        if (!skippedTrailingNewline && pos + i == fileLength - 1) {
                            skippedTrailingNewline = true;
                            continue;
                        }
                        newlineCount++;
                        if (newlineCount > maxLines) {
                            break;
                        }
                    }
                }
            }

            ByteArrayOutputStream combined = new ByteArrayOutputStream((int) totalRead);
            for (int i = chunks.size() - 1; i >= 0; i--) {
                byte[] chunk = chunks.get(i);
                combined.write(chunk, 0, chunk.length);
            }

            String text = combined.toString(StandardCharsets.UTF_8);
            if (pos > 0) {
                int firstNewline = text.indexOf('\n');
                if (firstNewline >= 0 && firstNewline + 1 < text.length()) {
                    text = text.substring(firstNewline + 1);
                }
            }

            String[] split = text.split("\\r?\\n");
            List<String> nonBlank = new ArrayList<>(Math.min(split.length, maxLines));
            for (String s : split) {
                if (s != null && !s.isBlank()) {
                    nonBlank.add(s);
                }
            }
            if (nonBlank.size() > maxLines) {
                return new ArrayList<>(nonBlank.subList(nonBlank.size() - maxLines, nonBlank.size()));
            }
            return nonBlank;
        } catch (IOException ex) {
            return List.of();
        }
    }

    public BufferedReader openLogReader(Path file, boolean isGzip) throws IOException {
        if (isGzip) {
            return new BufferedReader(
                    new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8));
        }
        return Files.newBufferedReader(file, StandardCharsets.UTF_8);
    }
}
