package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.browserservice.api.audit.AuditOutcome;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionTarget;
import jakarta.ws.rs.container.ContainerRequestContext;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;

class WebDriverAuditOrderingTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final String PAGE = "http://93.184.216.34/";

  @Test
  void overlappingCommandRecordsThePageTheNavigationLoaded() throws Exception {
    final WebDriverSession session =
        new WebDriverSession(
            SessionRecord.openOnGrid(
                ALICE,
                new SessionTarget.Grid("wd-1", "CHROME"),
                Duration.ofMinutes(5),
                Duration.ofMinutes(30)),
            "http://grid",
            null);
    final CountDownLatch navigating = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    WebDriverProxyResource resource = new WebDriverProxyResource();
    resource.proxyService = mock(WebDriverProxyService.class);
    resource.audit = mock(SessionAudit.class);
    resource.commands = new WebDriverAudit();
    resource.requestContext = mock(ContainerRequestContext.class);
    when(resource.requestContext.getProperty(anyString())).thenReturn(ALICE);
    when(resource.proxyService.findSession("wd-1")).thenReturn(Optional.of(session));
    AtomicReference<String> remembered = new AtomicReference<>();
    doAnswer(
            call -> {
              remembered.set(call.getArgument(1));
              return null;
            })
        .when(resource.proxyService)
        .auditUrl(eq(session), anyString());
    when(resource.proxyService.auditUrl(session)).thenAnswer(call -> remembered.get());
    doAnswer(
            call -> {
              if ("url".equals(call.getArgument(2))) {
                navigating.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
              }
              return new ProxyResponse(200, new byte[0], "application/json");
            })
        .when(resource.proxyService)
        .forward(anyString(), eq("wd-1"), anyString(), any(), eq(ALICE));

    byte[] body = ("{\"url\":\"" + PAGE + "\"}").getBytes(StandardCharsets.UTF_8);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      final Future<?> navigate =
          pool.submit(() -> resource.postSessionCommand("wd-1", "url", body));
      assertThat(navigating.await(5, TimeUnit.SECONDS)).isTrue();
      final Future<?> screenshot =
          pool.submit(() -> resource.getSessionCommand("wd-1", "screenshot"));
      ReentrantLock lock = (ReentrantLock) session.auditLock();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
      while (!lock.hasQueuedThreads() && System.nanoTime() < deadline) {
        Thread.onSpinWait();
      }
      release.countDown();
      navigate.get(5, TimeUnit.SECONDS);
      screenshot.get(5, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    verify(resource.audit)
        .record(
            AuditType.SCREENSHOT, "wd.screenshot", AuditOutcome.SUCCESS, ALICE, "wd-1", PAGE, null);
  }
}
