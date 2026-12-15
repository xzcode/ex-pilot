package io.execvori.runtime.spi;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Reviewed, immutable, bounded raster input, independent of workspace paths. */
public record RunImage(UUID attachmentId, String name, String mediaType, String sha256, byte[] bytes) {
    public static final int MAX_COUNT = 4;
    // Shared local transport limit, including room for base64 and task/profile text in 2 MiB frames.
    // A native model configuration can impose a smaller exact request/context budget.
    public static final int MAX_TOTAL_BYTES = 1024 * 1024;
    public static final long MAX_PIXELS = 8_000_000L;

    public RunImage {
        Objects.requireNonNull(attachmentId, "attachmentId");
        Objects.requireNonNull(name, "name");
        if (sha256 == null || !sha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid image identity");
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_TOTAL_BYTES)
            throw new IllegalArgumentException("Image exceeds the current 1 MiB input budget");
        bytes = bytes.clone();
        try {
            if (!sha256.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))))
                throw new IllegalArgumentException("Image content does not match its reviewed identity");
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        if (!"image/png".equals(mediaType) && !"image/jpeg".equals(mediaType))
            throw new IllegalArgumentException("Image input currently supports PNG and JPEG only");
        validateRaster(mediaType, bytes);
    }

    private static void validateRaster(String mediaType, byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Invalid raster image");
            var reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                if (!(mediaType.equals("image/png") && format.equals("png"))
                        && !(mediaType.equals("image/jpeg") && (format.equals("jpeg") || format.equals("jpg"))))
                    throw new IllegalArgumentException("Image bytes do not match the declared format");
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 4096 || height > 4096 || (long) width * height > MAX_PIXELS)
                    throw new IllegalArgumentException("Image dimensions exceed the bounded raster decode limit");
                if (reader.read(0) == null) throw new IllegalArgumentException("Image could not be decoded");
            } finally { reader.dispose(); }
        } catch (IOException | java.awt.image.ImagingOpException invalid) {
            throw new IllegalArgumentException("Image could not be decoded", invalid);
        }
    }

    @Override public byte[] bytes() { return bytes.clone(); }
    public int byteCount() { return bytes.length; }
    public String dataUrl() { return "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(bytes); }
    public static List<RunImage> reviewedList(List<RunImage> images) {
        var copy = List.copyOf(images);
        if (copy.size() > MAX_COUNT) throw new IllegalArgumentException("At most four images can be sent per task");
        long total = 0;
        var ids = new HashSet<UUID>();
        for (RunImage image : copy) {
            if (!ids.add(image.attachmentId())) throw new IllegalArgumentException("An image cannot be selected twice");
            total += image.byteCount();
        }
        if (total > MAX_TOTAL_BYTES) throw new IllegalArgumentException("Combined images exceed the current 1 MiB input budget");
        return copy;
    }
}
