package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PngDimensionsTest {
  private static byte[] image(String format) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertTrue(ImageIO.write(new BufferedImage(321, 23, BufferedImage.TYPE_INT_RGB), format, out));
    return out.toByteArray();
  }

  @Test
  void readsDimensionsWithoutDecodingPixelData() throws IOException {
    byte[] header = Arrays.copyOf(image("png"), 33);
    assertEquals(new PngDimensions(321, 23), PngDimensions.read(header));
  }

  @Test
  void usesImageIoWhenThePngHeaderIsUnavailable() throws IOException {
    assertEquals(new PngDimensions(321, 23), PngDimensions.read(image("bmp")));
  }

  @Test
  void doesNotTrustCorruptOrTruncatedHeaders() throws IOException {
    byte[] header = Arrays.copyOf(image("png"), 33);
    header[16] ^= 1; // Changes the width without updating the IHDR checksum.
    assertEquals(new PngDimensions(0, 0), PngDimensions.read(header));
    assertEquals(new PngDimensions(0, 0), PngDimensions.read(Arrays.copyOf(header, 16)));
  }

  @Test
  void rejectsUnsupportedCompressionEvenWhenTheChecksumMatches() throws IOException {
    byte[] header = Arrays.copyOf(image("png"), 33);
    header[26] = 1;
    CRC32 crc = new CRC32();
    crc.update(header, 12, 17);
    ByteBuffer.wrap(header).putInt(29, (int) crc.getValue());
    assertEquals(new PngDimensions(0, 0), PngDimensions.read(header));
  }

  @Test
  void screenshotRetainsTheOriginalBytesAndDimensions() throws IOException {
    byte[] bytes = image("png");
    byte[] original = bytes.clone();
    ScreenshotPng capture = ScreenshotPng.from(bytes);
    bytes[0] = 0;
    capture.png()[1] = 0;
    assertArrayEquals(original, capture.png());
    assertEquals(321, capture.width());
    assertEquals(23, capture.height());
    ScreenshotPng copy = new ScreenshotPng(capture.png(), capture.width(), capture.height());
    assertEquals(capture, copy);
    assertEquals(capture.hashCode(), copy.hashCode());
  }

  @Test
  void distinguishesMissingCapturesFromUnavailableDimensions() {
    assertThrows(IllegalArgumentException.class, () -> ScreenshotPng.from(null));
    assertThrows(IllegalArgumentException.class, () -> ScreenshotPng.from(new byte[0]));
    assertThrows(IllegalArgumentException.class, () -> new ScreenshotPng(new byte[] {1}, 12, 0));
    ScreenshotPng capture = ScreenshotPng.from(new byte[] {1, 2, 3});
    assertEquals(0, capture.width());
    assertEquals(0, capture.height());
    assertArrayEquals(new byte[] {1, 2, 3}, capture.png());
  }
}
