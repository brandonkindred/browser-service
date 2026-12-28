package io.browserservice.api.service;

import com.looksee.browser.DriverOps;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.CaptureScreenshotRef;
import io.browserservice.api.dto.ElementStateResponse;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.Rect;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.DriverBinding;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebElement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class CaptureService {

  private static final Logger log = LoggerFactory.getLogger(CaptureService.class);

  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final SessionRegistry registry;
  private final DriverFactory drivers;
  private final CaptureScreenshotCache cache;
  private final NavigationPolicy navigationPolicy;
  private final ScreenshotRenderer renderer;
  private final SessionExecutor executor;
  private final Duration idleTtl;
  private final Duration absoluteTtl;

  public CaptureService(
      SessionLifecycle lifecycle,
      SessionStore store,
      SessionRegistry registry,
      DriverFactory drivers,
      CaptureScreenshotCache cache,
      NavigationPolicy navigationPolicy,
      EngineProperties props,
      ScreenshotRenderer renderer,
      SessionExecutor executor) {
    this.lifecycle = lifecycle;
    this.store = store;
    this.registry = registry;
    this.drivers = drivers;
    this.cache = cache;
    this.navigationPolicy = navigationPolicy;
    this.renderer = renderer;
    this.executor = executor;
    this.idleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.absoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  @Audited(
      value = {AuditType.NAVIGATE, AuditType.SCREENSHOT},
      action = "capture")
  public CaptureResponse capture(CaptureRequest req, CallerId caller) {
    navigationPolicy.check(caller, req.url());
    ScreenshotStrategy strategy =
        req.strategy() == null ? ScreenshotStrategy.VIEWPORT : req.strategy();
    PngEncoding encoding = req.encoding() == null ? PngEncoding.BINARY : req.encoding();
    boolean includeSource = Boolean.TRUE.equals(req.includeSource());
    String xpath = req.xpath();

    registry.acquirePermit(req.browserType());
    SessionHandle handle = null;
    boolean opened = false;
    try {
      SessionRecord session;
      if (req.browserType().isMobile()) {
        MobileDevice device = drivers.createMobile(req.browserType());
        session = SessionRecord.open(caller, req.browserType(), idleTtl, absoluteTtl);
        handle = SessionHandle.mobile(session.id(), device);
      } else {
        DriverFactory.Desktop desktop = drivers.createDesktop(req.browserType());
        session = SessionRecord.open(caller, req.browserType(), idleTtl, absoluteTtl);
        handle = SessionHandle.desktop(session.id(), desktop);
      }
      lifecycle.open(session, handle);
      opened = true;

      // Session creation above stays outside the executor, as in SessionService. A rejection
      // here still reaches the finally block, which closes the session and frees its permit.
      return executor.run(
          handle.id(),
          caller,
          SessionExecutor.Policy.CAPTURE,
          sess -> {
            try {
              DriverBinding binding = sess.binding();
              DriverOps ops = binding.ops();
              try {
                ops.navigateTo(req.url());
              } catch (TimeoutException e) {
                // The browser did visit the URL, so a slow page is still audited.
                store.setAuditUrl(sess.id(), req.url());
                throw e;
              }
              store.setAuditUrl(sess.id(), req.url());
              ops.waitForPageToLoad();

              ElementStateResponse element = resolveElement(binding, xpath);

              ScreenshotPng shot = renderer.render(binding, strategy);
              byte[] pngBytes = shot.png();
              // An inline capture already has its bytes, so it gets an id but takes no memory.
              UUID captureId =
                  encoding == PngEncoding.BASE64
                      ? UUID.randomUUID()
                      : cache.put(caller, pngBytes, shot.width(), shot.height());
              CaptureScreenshotRef ref =
                  buildRef(captureId, pngBytes, shot.width(), shot.height(), encoding);

              String source = null;
              if (includeSource) {
                source = ops.getSource();
              }

              String currentUrl = binding.driver().getCurrentUrl();
              return new CaptureResponse(captureId, currentUrl, ref, source, element);
            } catch (RuntimeException e) {
              throw e;
            } catch (Exception e) {
              throw new UpstreamUnavailableException("capture failed: " + e.getMessage(), e);
            }
          });
    } finally {
      if (opened) {
        try {
          lifecycle.close(handle.id());
        } catch (Exception e) {
          log.warn("failed to clean up capture session {}: {}", handle.id(), e.toString());
        }
        // Does nothing if the close above quit the browser; frees it if not.
        handle.closeOnce();
      } else {
        if (handle != null) {
          handle.closeOnce();
        }
        registry.releasePermit(req.browserType());
      }
    }
  }

  private ElementStateResponse resolveElement(DriverBinding binding, String xpath) {
    if (xpath == null || xpath.isBlank()) {
      return null;
    }
    WebElement element;
    try {
      element = binding.ops().findElement(xpath);
    } catch (NoSuchElementException e) {
      return new ElementStateResponse(null, false, false, Map.of(), null);
    }
    String handle = binding.elements().put(element);
    boolean displayed;
    try {
      displayed = element.isDisplayed();
    } catch (Exception e) {
      displayed = false;
    }
    Map<String, String> attributes = binding.ops().extractAttributes(element);
    Rect rect;
    try {
      org.openqa.selenium.Rectangle r = element.getRect();
      rect = new Rect(r.x, r.y, r.width, r.height);
    } catch (Exception e) {
      rect = null;
    }
    return new ElementStateResponse(handle, true, displayed, attributes, rect);
  }

  private static CaptureScreenshotRef buildRef(
      UUID captureId, byte[] pngBytes, int width, int height, PngEncoding encoding) {
    if (encoding == PngEncoding.BASE64) {
      return new CaptureScreenshotRef(
          Base64.getEncoder().encodeToString(pngBytes), null, width, height);
    }
    return new CaptureScreenshotRef(
        null, "/v1/capture/" + captureId + "/screenshot", width, height);
  }

  /**
   * Fetches a deferred capture screenshot. Only the caller who made the capture can fetch it;
   * anyone else gets the same error as for an unknown id.
   */
  public CaptureScreenshotCache.CaptureEntry fetchScreenshot(UUID captureId, CallerId caller) {
    return cache.get(captureId, caller);
  }
}
