package io.browserservice.api.service;

import com.looksee.browser.DesktopDriver;
import com.looksee.browser.ScreenshotPng;
import com.looksee.browser.TouchDriver;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.ElementStateResponse;
import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.dto.Rect;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.service.SessionExecutor.Policy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverBinding;
import io.smallrye.faulttolerance.api.ApplyFaultTolerance;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebElement;

@Singleton
public class ElementOperationsService {

  private final SessionExecutor executor;
  private final ScreenshotRenderer renderer;

  public ElementOperationsService(SessionExecutor executor, ScreenshotRenderer renderer) {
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
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        DesktopDriver.class,
        () -> {},
        (h, driver) -> {
          WebElement element = h.binding().elements().get(req.elementHandle());
          driver.performAction(element, req.input(), req.action());
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "touch.tap")
  public void touch(UUID sessionId, CallerId caller, ElementTouchRequest req) {
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        TouchDriver.class,
        () -> {},
        (h, driver) -> {
          WebElement element = h.binding().elements().get(req.elementHandle());
          driver.performTouch(element, req.input(), req.action());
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
            return renderer.render(binding.ops().elementScreenshot(element));
          } catch (IOException e) {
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
