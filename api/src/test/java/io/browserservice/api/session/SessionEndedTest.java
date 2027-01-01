package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class SessionEndedTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  private final SessionStore store = spy(new InMemorySessionStore());
  private final SessionRegistry registry = new SessionRegistry(5, 5, false);
  private final Browser browser = mock(Browser.class);
  private final List<SessionEnded> published = new ArrayList<>();
  private final AtomicInteger quitsSeen = new AtomicInteger();
  private final AtomicReference<String> requestSeen = new AtomicReference<>();

  // The failing listener is first, so the recording one shows that it was still called.
  private final SessionLifecycle lifecycle =
      new SessionLifecycle(
          store,
          registry,
          new SessionEvents(
              List.of(
                  event -> {
                    throw new AssertionError("boom");
                  },
                  event -> {
                    requestSeen.set(MDC.get("request"));
                    quitsSeen.set(mockingDetails(browser).getInvocations().size());
                    published.add(event);
                  })));

  private SessionHandle open(Duration idle, Duration absolute) {
    SessionRecord session = SessionRecord.open(ALICE, BrowserType.CHROME, idle, absolute);
    SessionHandle handle =
        new SessionHandle(session.id(), DriverFactory.StartedDriver.unleased(browser));
    registry.acquirePermit(BrowserType.CHROME);
    lifecycle.open(session, handle);
    return handle;
  }

  private SessionHandle open() {
    return open(Duration.ofMinutes(5), Duration.ofMinutes(30));
  }

  private void assertPublishedOnce(SessionHandle handle, SessionEnded.Reason reason) {
    assertThat(published).hasSize(1);
    assertThat(published.get(0).id()).isEqualTo(handle.id());
    assertThat(published.get(0).kind()).isEqualTo(SessionKind.V1);
    assertThat(published.get(0).reason()).isEqualTo(reason);
    assertThat(quitsSeen).as("browser quit before publishing").hasValueGreaterThan(0);
  }

  @Test
  void closeIsPublishedOnce() {
    SessionHandle handle = open();

    assertThat(lifecycle.close(handle.id(), SessionEnded.Reason.CLIENT_CLOSED)).isPresent();
    assertThat(lifecycle.close(handle.id(), SessionEnded.Reason.CLIENT_CLOSED)).isEmpty();

    assertPublishedOnce(handle, SessionEnded.Reason.CLIENT_CLOSED);
  }

  @Test
  void idleExpiryIsPublished() {
    SessionHandle handle = open(Duration.ofSeconds(1), Duration.ofMinutes(30));

    lifecycle.expire(handle.id(), Instant.now().plusSeconds(60), false);

    assertPublishedOnce(handle, SessionEnded.Reason.IDLE);
  }

  @Test
  void absoluteExpiryIsPublished() {
    SessionHandle handle = open(Duration.ofMinutes(5), Duration.ofSeconds(1));

    lifecycle.expire(handle.id(), Instant.now().plusSeconds(60), false);

    assertPublishedOnce(handle, SessionEnded.Reason.ABSOLUTE);
  }

  @Test
  void closeThatRacesTheReaperIsPublishedOnce() {
    SessionHandle handle = open(Duration.ZERO, Duration.ofMinutes(30));
    Instant later = Instant.now().plusSeconds(60);

    lifecycle.close(handle.id(), SessionEnded.Reason.CLIENT_CLOSED);
    assertThat(lifecycle.expire(handle.id(), later, false)).isEmpty();

    assertPublishedOnce(handle, SessionEnded.Reason.CLIENT_CLOSED);
  }

  @Test
  void orphanIsPublishedOnce() {
    SessionHandle handle = open();
    store.close(handle.id());
    SessionReaper reaper =
        new SessionReaper(
            lifecycle, store, registry, new SimpleMeterRegistry(), mock(ProxySessionCloser.class));

    reaper.reap();
    reaper.reap();

    assertPublishedOnce(handle, SessionEnded.Reason.ORPHANED);
  }

  // The record goes first, so a sweep in between sees a driver with no record.
  @Test
  void sweepDuringCloseDoesNotTakeTheSessionForAnOrphan() {
    SessionHandle handle = open();
    doAnswer(
            call -> {
              Object closed = call.callRealMethod();
              assertThat(lifecycle.discardOrphan(handle.id())).isFalse();
              return closed;
            })
        .when(store)
        .close(handle.id());

    lifecycle.close(handle.id(), SessionEnded.Reason.CLIENT_CLOSED);

    assertPublishedOnce(handle, SessionEnded.Reason.CLIENT_CLOSED);
  }

  // One close takes the record, while another finds none and is the one that quits the browser.
  @Test
  void nothingIsPublishedUntilTheOverlappingCloseHasQuitTheBrowser() throws Exception {
    SessionHandle handle = open();
    CountDownLatch quitting = new CountDownLatch(1);
    CountDownLatch quit = new CountDownLatch(1);
    doAnswer(
            call -> {
              quitting.countDown();
              assertThat(quit.await(10, TimeUnit.SECONDS)).isTrue();
              return null;
            })
        .when(browser)
        .close();

    try (ExecutorService other = Executors.newSingleThreadExecutor()) {
      List<Future<?>> second = new ArrayList<>();
      doAnswer(
              call -> {
                Object closed = call.callRealMethod();
                if (((Optional<?>) closed).isPresent()) {
                  second.add(
                      other.submit(
                          () ->
                              lifecycle.close(handle.id(), SessionEnded.Reason.CAPTURE_FINISHED)));
                  assertThat(quitting.await(10, TimeUnit.SECONDS)).isTrue();
                }
                return closed;
              })
          .when(store)
          .close(handle.id());

      MDC.put("request", "the-client");
      try {
        lifecycle.close(handle.id(), SessionEnded.Reason.CLIENT_CLOSED);
      } finally {
        MDC.remove("request");
      }
      assertThat(published).isEmpty();

      quit.countDown();
      second.get(0).get(10, TimeUnit.SECONDS);
    }

    assertPublishedOnce(handle, SessionEnded.Reason.CLIENT_CLOSED);
    // Published by the other thread, but as the request that ended the session.
    assertThat(requestSeen).hasValue("the-client");
  }
}
