package com.looksee.browser;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;

/** Dimensions of a screenshot in bitmap pixels, or (0, 0) when unavailable. */
public record PngDimensions(int width, int height) {
  private static final long PNG_SIGNATURE = 0x89504E470D0A1A0AL;
  private static final int IHDR = 0x49484452;
  private static final int IHDR_DATA_LENGTH = 13;
  private static final int HEADER_BYTES = 33;
  private static final PngDimensions UNKNOWN = new PngDimensions(0, 0);

  /** Reads the fixed-size PNG header, falling back to ImageIO if the header is unusable. */
  public static PngDimensions read(byte[] png) {
    if (png == null || png.length == 0) {
      return UNKNOWN;
    }
    if (png.length >= HEADER_BYTES) {
      ByteBuffer header = ByteBuffer.wrap(png);
      if (header.getLong() == PNG_SIGNATURE
          && header.getInt() == IHDR_DATA_LENGTH
          && header.getInt() == IHDR) {
        int width = header.getInt();
        int height = header.getInt();
        CRC32 crc = new CRC32();
        crc.update(png, 12, Integer.BYTES + IHDR_DATA_LENGTH);
        if (width > 0
            && height > 0
            && hasSupportedFormat(header)
            && header.getInt(29) == (int) crc.getValue()) {
          return new PngDimensions(width, height);
        }
      }
    }
    return decodeDimensions(png);
  }

  // Third-party ImageIO readers may throw unchecked exceptions for damaged images.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  private static PngDimensions decodeDimensions(byte[] png) {
    try {
      BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
      if (image != null) {
        return new PngDimensions(image.getWidth(), image.getHeight());
      }
    } catch (IOException | RuntimeException ignored) {
      // Callers can still return the captured bytes when dimensions are unavailable.
    }
    return UNKNOWN;
  }

  private static boolean hasSupportedFormat(ByteBuffer header) {
    int depth = header.get(24);
    int colorType = header.get(25);
    boolean validDepth =
        switch (colorType) {
          case 0 -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
          case 3 -> depth == 1 || depth == 2 || depth == 4 || depth == 8;
          case 2, 4, 6 -> depth == 8 || depth == 16;
          default -> false;
        };
    // PNG defines compression and filter method zero, and interlace methods zero and one.
    return validDepth
        && header.get(26) == 0
        && header.get(27) == 0
        && (header.get(28) == 0 || header.get(28) == 1);
  }
}
