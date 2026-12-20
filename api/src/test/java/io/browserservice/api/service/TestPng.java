package io.browserservice.api.service;

import com.looksee.browser.ScreenshotPng;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

/** Builds real PNG payloads for screenshot tests. */
final class TestPng {

  private TestPng() {}

  static ScreenshotPng of(int width, int height) {
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
      return ScreenshotPng.from(out.toByteArray());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
