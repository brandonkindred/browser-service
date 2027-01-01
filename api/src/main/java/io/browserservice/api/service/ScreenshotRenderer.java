package io.browserservice.api.service;

import com.looksee.browser.DriverScreenshot;
import com.looksee.browser.PageScreenshot;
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
 * The driver says which of the two it delivers.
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
    return render(binding.ops().pageScreenshot(toEngine(strategy)));
  }

  /** Takes the screenshot, encoding it only if the driver does not deliver PNG. */
  public ScreenshotPng render(DriverScreenshot screenshot) throws IOException {
    return switch (screenshot) {
      case DriverScreenshot.Png png -> passthrough(png.capture());
      // Only the encoding is timed, so the capture happens first.
      case DriverScreenshot.Bitmap bitmap -> reencode(bitmap.capture().take());
    };
  }

  private static PageScreenshot toEngine(ScreenshotStrategy strategy) {
    return switch (strategy) {
      case VIEWPORT -> PageScreenshot.VIEWPORT;
      case FULL_PAGE_SHUTTERBUG -> PageScreenshot.FULL_PAGE_SHUTTERBUG;
      case FULL_PAGE_ASHOT -> PageScreenshot.FULL_PAGE_ASHOT;
      case FULL_PAGE_SHUTTERBUG_PAUSED -> PageScreenshot.FULL_PAGE_SHUTTERBUG_PAUSED;
    };
  }

  /** Records a screenshot that the engine already delivers as PNG (no decode or encode). */
  private ScreenshotPng passthrough(DriverScreenshot.Capture<ScreenshotPng> capture)
      throws IOException {
    long start = System.nanoTime();
    try {
      return capture.take();
    } finally {
      passthroughTimer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }
  }

  /** Encodes a bitmap once, taking dimensions from the bitmap rather than decoding the PNG. */
  private ScreenshotPng reencode(BufferedImage image) {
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
}
