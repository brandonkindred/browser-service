package io.browserservice.api.service;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.session.DriverBinding;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.inject.Singleton;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Single place that turns a screenshot strategy into PNG bytes plus dimensions. Viewport and mobile
 * captures are passed through untouched; stitched and desktop-element captures are encoded once.
 */
@Singleton
public class ScreenshotRenderer {

  static final String METER = "screenshot.encode";
  static final String PATH_PASSTHROUGH = "passthrough";
  static final String PATH_REENCODE = "reencode";

  private final Timer passthroughTimer;
  private final Timer reencodeTimer;

  /** Creates a renderer that records {@code screenshot.encode} timings on the given registry. */
  public ScreenshotRenderer(MeterRegistry meters) {
    this.passthroughTimer = timer(meters, PATH_PASSTHROUGH);
    this.reencodeTimer = timer(meters, PATH_REENCODE);
  }

  /** Renders a page screenshot from the driver using the given strategy. */
  public ScreenshotPng render(DriverBinding binding, ScreenshotStrategy strategy)
      throws IOException {
    if (binding.isMobile()) {
      // Appium cannot stitch, so every strategy means the viewport.
      MobileDevice device = binding.asMobileDevice();
      return passthrough(device::getViewportScreenshot);
    }
    Browser browser = binding.asBrowser();
    return switch (strategy) {
      case VIEWPORT -> passthrough(browser::getViewportScreenshot);
      case FULL_PAGE_SHUTTERBUG -> reencode(browser.getFullPageScreenshot());
      case FULL_PAGE_ASHOT -> reencode(browser.getFullPageScreenshotAshot());
      case FULL_PAGE_SHUTTERBUG_PAUSED -> reencode(browser.getFullPageScreenshotShutterbug());
    };
  }

  /** Records a screenshot that the engine already delivered as PNG (no decode or encode). */
  public ScreenshotPng passthrough(PngSupplier supplier) throws IOException {
    long start = System.nanoTime();
    try {
      return supplier.get();
    } finally {
      passthroughTimer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }
  }

  /** Encodes a bitmap once, taking dimensions from the bitmap rather than decoding the PNG. */
  public ScreenshotPng reencode(BufferedImage image) {
    long start = System.nanoTime();
    try {
      byte[] png = ScreenshotCodec.toPng(image);
      return new ScreenshotPng(png, image.getWidth(), image.getHeight());
    } finally {
      reencodeTimer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }
  }

  private static Timer timer(MeterRegistry meters, String path) {
    return Timer.builder(METER)
        .description("Time spent producing screenshot PNG bytes")
        .tag("path", path)
        .register(meters);
  }

  /** Supplies engine PNG bytes. */
  @FunctionalInterface
  public interface PngSupplier {
    /** Returns the captured PNG. */
    ScreenshotPng get() throws IOException;
  }
}
