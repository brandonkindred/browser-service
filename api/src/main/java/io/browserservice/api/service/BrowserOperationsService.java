package io.browserservice.api.service;

import com.looksee.browser.Browser;
import com.looksee.browser.DriverOps;
import com.looksee.browser.ScreenshotPng;
import com.looksee.browser.utils.HtmlUtils;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.dto.DomRemovePreset;
import io.browserservice.api.dto.DomRemoveRequest;
import io.browserservice.api.dto.ExecuteRequest;
import io.browserservice.api.dto.ExecuteResponse;
import io.browserservice.api.dto.MouseMoveRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.NavigateResponse;
import io.browserservice.api.dto.NavigateStatus;
import io.browserservice.api.dto.PageSourceResponse;
import io.browserservice.api.dto.PageStatusResponse;
import io.browserservice.api.dto.ScrollOffset;
import io.browserservice.api.dto.ScrollRequest;
import io.browserservice.api.dto.Viewport;
import io.browserservice.api.dto.ViewportStateResponse;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.ValidationFailedException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.service.SessionExecutor.Policy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.DriverBinding;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionStore;
import io.smallrye.faulttolerance.api.ApplyFaultTolerance;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.util.UUID;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Point;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.MoveTargetOutOfBoundsException;

@Singleton
public class BrowserOperationsService {

  private final SessionService sessionService;
  private final NavigationPolicy navigationPolicy;
  private final ScreenshotRenderer renderer;
  private final SessionExecutor executor;
  private final SessionStore store;

  public BrowserOperationsService(
      SessionService sessionService,
      NavigationPolicy navigationPolicy,
      ScreenshotRenderer renderer,
      SessionExecutor executor,
      SessionStore store) {
    this.store = store;
    this.sessionService = sessionService;
    this.navigationPolicy = navigationPolicy;
    this.renderer = renderer;
    this.executor = executor;
  }

  @Audited(value = AuditType.NAVIGATE, action = "navigate")
  public NavigateResponse navigate(UUID sessionId, CallerId caller, NavigateRequest req) {
    // Authorize first so an unauthenticated caller can't use differential 400 vs 403 responses
    // to probe whether arbitrary hostnames resolve to internal IPs.
    sessionService.requireOwner(sessionId, caller);
    navigationPolicy.check(caller, req.url());
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          try {
            DriverOps ops = h.binding().ops();
            ops.navigateTo(req.url());
            // Under the lock, so later operations see the URL in execution order.
            store.setAuditUrl(h.id(), req.url());
            ops.waitForPageToLoad();
            return new NavigateResponse(
                h.binding().driver().getCurrentUrl(), NavigateStatus.LOADED);
          } catch (TimeoutException e) {
            store.setAuditUrl(h.id(), req.url());
            return new NavigateResponse(safeUrl(h.binding().driver()), NavigateStatus.TIMEOUT);
          } catch (WebDriverException e) {
            // Real driver failures (UnreachableBrowserException etc.) must reach the
            // guard so the circuit breaker can trip on a dead replica. Without this
            // re-throw, the RuntimeException catch below would mask them as ERROR.
            throw e;
          } catch (RuntimeException e) {
            return new NavigateResponse(safeUrl(h.binding().driver()), NavigateStatus.ERROR);
          }
        });
  }

  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY_WITH_TIMEOUT)
  public PageSourceResponse getSource(UUID sessionId, CallerId caller) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          String src = h.binding().ops().getSource();
          return new PageSourceResponse(safeUrl(h.binding().driver()), src);
        });
  }

  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY_WITH_TIMEOUT)
  public PageStatusResponse getStatus(UUID sessionId, CallerId caller) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          boolean is503;
          try {
            String html = h.binding().ops().getSource();
            is503 = HtmlUtils.is503Error(html);
          } catch (WebDriverException e) {
            // Driver-level failure must reach the guard so the breaker can trip and
            // @Retry can re-attempt. Swallowing it here defeats both.
            throw e;
          } catch (RuntimeException e) {
            // Page-source parse / HtmlUtils errors fall back to is503=false. Narrower
            // than Exception so Errors (OOM, etc.) keep propagating.
            is503 = false;
          }
          return new PageStatusResponse(safeUrl(h.binding().driver()), is503);
        });
  }

  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY_WITH_TIMEOUT)
  public ViewportStateResponse getViewport(UUID sessionId, CallerId caller) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          Dimension size = h.binding().driver().manage().window().getSize();
          Point scroll = h.binding().ops().getViewportScrollOffset();
          return new ViewportStateResponse(
              new Viewport(size.getWidth(), size.getHeight()),
              new ScrollOffset(scroll.getX(), scroll.getY()));
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "scroll")
  public ScrollOffset scroll(UUID sessionId, CallerId caller, ScrollRequest req) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          performScroll(h.binding(), req);
          Point scroll = h.binding().ops().getViewportScrollOffset();
          return new ScrollOffset(scroll.getX(), scroll.getY());
        });
  }

  @Audited(value = AuditType.SCREENSHOT, action = "screenshot.page")
  @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY)
  public ScreenshotPng pageScreenshot(
      UUID sessionId, CallerId caller, io.browserservice.api.dto.ScreenshotStrategy strategy) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          try {
            return renderer.render(h.binding(), strategy);
          } catch (IOException e) {
            throw new io.browserservice.api.error.UpstreamUnavailableException(
                "failed to capture screenshot: " + e.getMessage(), e);
          }
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "dom.remove")
  public void removeDom(UUID sessionId, CallerId caller, DomRemoveRequest req) {
    SessionRecord session = sessionService.requireOwner(sessionId, caller);
    if (session.mobile()) {
      throw new DesktopSessionRequiredException();
    }
    if (req.preset() == DomRemovePreset.BY_CLASS
        && (req.value() == null || req.value().isBlank())) {
      throw new ValidationFailedException("value is required when preset == BY_CLASS");
    }
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          Browser browser = h.binding().asBrowser();
          switch (req.preset()) {
            case DRIFT_CHAT -> browser.removeDriftChat();
            case GDPR_MODAL -> browser.removeGDPRmodals();
            case GDPR -> browser.removeGDPR();
            case BY_CLASS -> browser.removeElement(req.value());
          }
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "mouse.move")
  public void moveMouse(UUID sessionId, CallerId caller, MouseMoveRequest req) {
    SessionRecord session = sessionService.requireOwner(sessionId, caller);
    if (session.mobile()) {
      throw new DesktopSessionRequiredException();
    }
    executor.runVoid(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          Browser browser = h.binding().asBrowser();
          try {
            switch (req.mode()) {
              case OUT_OF_FRAME -> browser.moveMouseOutOfFrame();
              case TO_NON_INTERACTIVE -> {
                if (req.x() == null || req.y() == null) {
                  throw new ValidationFailedException(
                      "x and y are required for TO_NON_INTERACTIVE");
                }
                browser.moveMouseToNonInteractive(new Point(req.x(), req.y()));
              }
            }
          } catch (MoveTargetOutOfBoundsException e) {
            throw new ValidationFailedException("mouse move target is outside the viewport", e);
          }
        });
  }

  @Audited(value = AuditType.DOM_ACTION, action = "script.execute")
  public ExecuteResponse executeScript(UUID sessionId, CallerId caller, ExecuteRequest req) {
    return executor.run(
        sessionId,
        caller,
        Policy.INTERACTIVE,
        h -> {
          JavascriptExecutor js = (JavascriptExecutor) h.binding().driver();
          Object[] args = req.args() == null ? new Object[0] : req.args().toArray();
          Object result = js.executeScript(req.script(), args);
          return new ExecuteResponse(result);
        });
  }

  private void performScroll(DriverBinding binding, ScrollRequest req) {
    DriverOps ops = binding.ops();
    switch (req.mode()) {
      case TO_TOP -> ops.scrollToTopOfPage();
      case TO_BOTTOM -> ops.scrollToBottomOfPage();
      case TO_ELEMENT -> {
        if (req.elementHandle() == null || req.elementHandle().isBlank()) {
          throw new ValidationFailedException("element_handle is required for TO_ELEMENT");
        }
        ops.scrollToElement(binding.elements().get(req.elementHandle()));
      }
      case TO_ELEMENT_CENTERED -> {
        if (req.elementHandle() == null || req.elementHandle().isBlank()) {
          throw new ValidationFailedException("element_handle is required for TO_ELEMENT_CENTERED");
        }
        WebElement el = binding.elements().get(req.elementHandle());
        if (binding.isMobile()) {
          ops.scrollToElement(el);
        } else {
          binding.asBrowser().scrollToElementCentered(el);
        }
      }
      case DOWN_PERCENT -> {
        if (req.percent() == null) {
          throw new ValidationFailedException("percent is required for DOWN_PERCENT");
        }
        ops.scrollDownPercent(req.percent());
      }
      case DOWN_FULL -> ops.scrollDownFull();
    }
  }

  private static String safeUrl(WebDriver driver) {
    try {
      return driver.getCurrentUrl();
    } catch (Exception e) {
      return null;
    }
  }
}
