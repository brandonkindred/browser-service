package io.browserservice.api.service;

import com.looksee.browser.Browser;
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
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebElement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class CaptureService {

  private static final Logger log = LoggerFactory.getLogger(CaptureService.class);

  private final SessionRegistry registry;
  private final SessionLocks locks;
  private final DriverFactory drivers;
  private final CaptureScreenshotCache cache;
  private final UrlSafetyValidator urlValidator;
  private final ScreenshotRenderer renderer;
  private final SeleniumGuard guard;
  private final Duration idleTtl;
  private final Duration absoluteTtl;

  public CaptureService(
      SessionRegistry registry,
      SessionLocks locks,
      DriverFactory drivers,
      CaptureScreenshotCache cache,
      UrlSafetyValidator urlValidator,
      EngineProperties props,
      ScreenshotRenderer renderer,
      SeleniumGuard guard) {
    this.registry = registry;
    this.locks = locks;
    this.drivers = drivers;
    this.cache = cache;
    this.urlValidator = urlValidator;
    this.renderer = renderer;
    this.guard = guard;
    this.idleTtl = Duration.ofSeconds(props.session().idleTtlSeconds());
    this.absoluteTtl = Duration.ofSeconds(props.session().absoluteTtlSeconds());
  }

  @Audited(
      value = {AuditType.NAVIGATE, AuditType.SCREENSHOT},
      action = "capture")
  public CaptureResponse capture(CaptureRequest req, CallerId caller) {
    urlValidator.validate(req.url());
    ScreenshotStrategy strategy =
        req.strategy() == null ? ScreenshotStrategy.VIEWPORT : req.strategy();
    PngEncoding encoding = req.encoding() == null ? PngEncoding.BINARY : req.encoding();
    boolean includeSource = Boolean.TRUE.equals(req.includeSource());
    String xpath = req.xpath();

    registry.acquirePermit();
    SessionHandle handle = null;
    try {
      if (req.browserType().isMobile()) {
        MobileDevice device = drivers.createMobile(req.browserType());
        handle = SessionHandle.mobile(device, caller, req.browserType(), idleTtl, absoluteTtl);
      } else {
        Browser browser = drivers.createDesktop(req.browserType());
        handle = SessionHandle.desktop(browser, caller, req.browserType(), idleTtl, absoluteTtl);
      }
      registry.register(handle);

      SessionHandle h = handle;
      // Session creation above stays outside the guard, as in SessionService. A rejection
      // here still reaches the finally block, which closes the session and frees its permit.
      return guard.executeCapture(
          () ->
              locks.doWithLock(
                  h,
                  sess -> {
                    try {
                      DriverOps ops = sess.ops();
                      ops.navigateTo(req.url());
                      sess.auditUrl(req.url());
                      ops.waitForPageToLoad();

                      ElementStateResponse element = resolveElement(sess, xpath);

                      ScreenshotPng shot = renderer.render(sess, strategy);
                      byte[] pngBytes = shot.png();
                      UUID captureId = cache.put(pngBytes, shot.width(), shot.height());
                      CaptureScreenshotRef ref =
                          buildRef(captureId, pngBytes, shot.width(), shot.height(), encoding);

                      String source = null;
                      if (includeSource) {
                        source = ops.getSource();
                      }

                      String currentUrl = sess.driver().getCurrentUrl();
                      return new CaptureResponse(captureId, currentUrl, ref, source, element);
                    } catch (RuntimeException e) {
                      throw e;
                    } catch (Exception e) {
                      throw new UpstreamUnavailableException(
                          "capture failed: " + e.getMessage(), e);
                    }
                  }));
    } catch (RuntimeException e) {
      // If handle was created but register hadn't occurred we still need to release the permit.
      if (handle == null) {
        registry.releasePermit();
      }
      throw e;
    } finally {
      if (handle != null) {
        try {
          registry.remove(handle.id());
        } catch (Exception e) {
          log.warn("failed to clean up capture session {}: {}", handle.id(), e.toString());
        }
      }
    }
  }

  private ElementStateResponse resolveElement(SessionHandle sess, String xpath) {
    if (xpath == null || xpath.isBlank()) {
      return null;
    }
    WebElement element;
    try {
      element = sess.ops().findElement(xpath);
    } catch (NoSuchElementException e) {
      return new ElementStateResponse(null, false, false, Map.of(), null);
    }
    String handle = sess.elements().put(element);
    boolean displayed;
    try {
      displayed = element.isDisplayed();
    } catch (Exception e) {
      displayed = false;
    }
    Map<String, String> attributes = sess.ops().extractAttributes(element);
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
   * Fetches a deferred capture screenshot. The {@code caller} is threaded through for symmetry with
   * other endpoints; cross-caller cache isolation (rejecting a fetch when the caller did not author
   * the capture) is a deferred follow-up.
   */
  public CaptureScreenshotCache.CaptureEntry fetchScreenshot(UUID captureId, CallerId caller) {
    return cache.get(captureId);
  }
}
