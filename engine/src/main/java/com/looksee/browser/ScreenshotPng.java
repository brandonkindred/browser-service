package com.looksee.browser;

import java.util.Arrays;

/** Immutable captured PNG and its bitmap dimensions. */
public record ScreenshotPng(byte[] png, int width, int height) {
  /** Takes a snapshot of the caller's bytes. */
  public ScreenshotPng {
    if (png == null || png.length == 0) {
      throw new IllegalArgumentException("Screenshot bytes are missing");
    }
    if (width < 0 || height < 0 || (width == 0) != (height == 0)) {
      throw new IllegalArgumentException("Dimensions must be positive or both zero");
    }
    png = png.clone();
  }

  /** Creates a screenshot using the dimensions in the captured bytes. */
  public static ScreenshotPng from(byte[] png) {
    PngDimensions dimensions = PngDimensions.read(png);
    return new ScreenshotPng(png, dimensions.width(), dimensions.height());
  }

  @Override
  public byte[] png() {
    return png.clone();
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ScreenshotPng screenshot
        && width == screenshot.width
        && height == screenshot.height
        && Arrays.equals(png, screenshot.png);
  }

  @Override
  public int hashCode() {
    return (Arrays.hashCode(png) * 31 + width) * 31 + height;
  }
}
