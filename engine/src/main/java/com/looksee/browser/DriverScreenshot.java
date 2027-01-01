package com.looksee.browser;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * A screenshot that a driver is ready to take. The type says what the driver delivers, and nothing
 * is captured until {@link Capture#take()} is called, so a caller can time the two kinds apart.
 */
public sealed interface DriverScreenshot {

  /** The driver delivers PNG bytes, which need no decoding or encoding. */
  record Png(Capture<ScreenshotPng> capture) implements DriverScreenshot {}

  /** The driver delivers a bitmap, which the caller has to encode. */
  record Bitmap(Capture<BufferedImage> capture) implements DriverScreenshot {}

  /** Takes the screenshot. */
  @FunctionalInterface
  interface Capture<T> {
    /** Returns the captured image. */
    T take() throws IOException;
  }
}
