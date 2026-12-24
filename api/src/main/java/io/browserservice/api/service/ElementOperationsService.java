package io.browserservice.api.service;

import com.looksee.browser.ActionFactory;
import com.looksee.browser.MobileActionFactory;
import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.ElementStateResponse;
import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.dto.Rect;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.MobileSessionRequiredException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.service.SessionExecutor.Policy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverBinding;
import io.smallrye.faulttolerance.api.ApplyFaultTolerance;
import jakarta.inject.Singleton;
import java.util.Map;
import java.util.UUID;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebElement;

@Singleton
public class ElementOperationsService {

  private final SessionService sessionService;
  private final SessionExecutor executor;
  private final ScreenshotRenderer renderer;

  public ElementOperationsService(
      SessionService sessionService, SessionExecutor executor, ScreenshotRenderer renderer) {
    this.sessionService = sessionService;
    this.executor = executor;
    this.renderer = renderer;
  }

  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY_WITH_TIMEOUT)
  public ElementStateResponse find(UUID sessionId, CallerId caller, FindElementRequest req) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          DriverBinding binding = h.binding();
          WebElement element;
          try {
            element = binding.ops().findElement(req.xpath());
          } catch (NoSuchElementException e) {
            return new ElementStateResponse(null, false, false, Map.of(), null);
          }

          // Read everything that might throw BEFORE registering the handle, so a retry
          // after a mid-read WebDriverException doesn't leak an orphaned entry.
          boolean displayed = safeIsDisplayed(element);
          Map<String, String> attributes = binding.ops().extractAttributes(element);
          Rect rect = safeRect(element);
          String id = binding.elements().put(element);
          return new ElementStateResponse(id, true, displayed, attributes, rect);
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "element.action")
  public void action(UUID sessionId, CallerId caller, ElementActionRequest req) {
    // Checked before the executor so a wrong session type is reported without waiting on the lock.
    if (sessionService.requireOwner(sessionId, caller).record().mobile()) {
      throw new DesktopSessionRequiredException();
    }
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          DriverBinding binding = h.binding();
          WebElement element = binding.elements().get(req.elementHandle());
          new ActionFactory(binding.asBrowser().getDriver())
              .execAction(element, req.input(), req.action());
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "touch.tap")
  public void touch(UUID sessionId, CallerId caller, ElementTouchRequest req) {
    if (!sessionService.requireOwner(sessionId, caller).record().mobile()) {
      throw new MobileSessionRequiredException();
    }
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          DriverBinding binding = h.binding();
          WebElement element = binding.elements().get(req.elementHandle());
          new MobileActionFactory(binding.asMobileDevice().getDriver())
              .execAction(element, req.input(), req.action());
        });
  }

  @Audited(value = AuditType.SCREENSHOT, action = "screenshot.element")
  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY)
  public ScreenshotPng elementScreenshot(
      UUID sessionId, CallerId caller, ElementScreenshotRequest req) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          DriverBinding binding = h.binding();
          WebElement element = binding.elements().get(req.elementHandle());
          try {
            return binding.isMobile()
                ? renderer.passthrough(() -> binding.asMobileDevice().getElementScreenshot(element))
                : renderer.reencode(binding.asBrowser().getElementScreenshot(element));
          } catch (RuntimeException e) {
            throw e;
          } catch (Exception e) {
            throw new UpstreamUnavailableException(
                "failed to capture element screenshot: " + e.getMessage(), e);
          }
        });
  }

  private static boolean safeIsDisplayed(WebElement element) {
    try {
      return element.isDisplayed();
    } catch (Exception e) {
      return false;
    }
  }

  private static Rect safeRect(WebElement element) {
    try {
      org.openqa.selenium.Rectangle r = element.getRect();
      return new Rect(r.x, r.y, r.width, r.height);
    } catch (Exception e) {
      return null;
    }
  }
}
