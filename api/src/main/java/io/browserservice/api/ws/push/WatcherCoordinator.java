package io.browserservice.api.ws.push;

import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.ws.WsConnectionState;
import io.browserservice.api.ws.WsSessionConnections;
import jakarta.inject.Named;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Owns the lifecycle of the per-session WS event watchers (alerts, console, navigation).
 *
 * <ul>
 *   <li>Watchers start when the <strong>first</strong> WS connection binds to a session.
 *   <li>Watchers stop when the <strong>last</strong> connection unbinds, or when a tick discovers
 *       the session has been removed from the registry (manual close, reaper).
 *   <li>Each watched session has one task ({@link SessionPoll}) that drives all of its watchers at
 *       their own periods.
 *   <li>All timing shares the single application-wide {@code ws-scheduler} and all ticks run on the
 *       shared, bounded {@code ws-watcher} pool; we never allocate either one per session.
 * </ul>
 */
@Component
public class WatcherCoordinator {

  private static final Logger log = LoggerFactory.getLogger(WatcherCoordinator.class);

  private final WsSessionConnections connections;
  private final SessionRegistry registry;
  private final SessionLocks locks;
  private final EventBroadcaster broadcaster;
  private final ScheduledExecutorService scheduler;
  private final ThreadPoolExecutor watcherPool;
  private final Set<UUID> polling = ConcurrentHashMap.newKeySet();
  private final EngineProperties.WebSocketProps props;

  private final ConcurrentHashMap<UUID, SessionPoll> running = new ConcurrentHashMap<>();

  /**
   * Per-session lock serializing first-attach and last-detach against each other so a concurrent
   * {@code last-detach + first-attach} interleaving can't cancel a newly started poll (or leave
   * orphans). An entry is removed when its holder leaves the session with no bound connections, so
   * always lock through {@link #lockSession} and unlock through {@link #unlockSession}.
   */
  private final ConcurrentHashMap<UUID, ReentrantLock> sessionLocks = new ConcurrentHashMap<>();

  public WatcherCoordinator(
      WsSessionConnections connections,
      SessionRegistry registry,
      SessionLocks locks,
      EventBroadcaster broadcaster,
      @Named("webSocketScheduler") ScheduledExecutorService webSocketScheduler,
      @Named("webSocketWatcherPool") ThreadPoolExecutor webSocketWatcherPool,
      EngineProperties props) {
    this.connections = connections;
    this.registry = registry;
    this.locks = locks;
    this.broadcaster = broadcaster;
    this.scheduler = webSocketScheduler;
    this.watcherPool = webSocketWatcherPool;
    this.props = props.webSocket();
  }

  public void onSessionAttached(UUID sessionId, WsConnectionState conn) {
    ReentrantLock guard = lockSession(sessionId);
    try {
      boolean isFirst = connections.attach(sessionId, conn);
      if (!isFirst) {
        return;
      }
      SessionHandle handle = registry.find(sessionId).orElse(null);
      if (handle == null) {
        // Session vanished between bind and watcher start; clean up the entry we just added.
        connections.detach(sessionId, conn);
        return;
      }
      List<SessionEventWatcher> watchers = buildWatchers(sessionId, handle);
      if (watchers.isEmpty()) {
        return;
      }
      SessionPoll poll =
          new SessionPoll(
              sessionId,
              watchers,
              scheduler,
              watcherPool,
              polling,
              () -> isAlive(sessionId),
              () -> stopWatchers(sessionId),
              System::nanoTime);
      running.put(sessionId, poll);
      poll.start();
      log.debug("ws watchers started session={} count={}", sessionId, watchers.size());
    } finally {
      unlockSession(sessionId, guard);
    }
  }

  public void onSessionDetached(UUID sessionId, WsConnectionState conn) {
    ReentrantLock guard = lockSession(sessionId);
    try {
      boolean isLast = connections.detach(sessionId, conn);
      if (isLast) {
        stopWatchers(sessionId);
      }
    } finally {
      unlockSession(sessionId, guard);
    }
  }

  private ReentrantLock lockSession(UUID sessionId) {
    while (true) {
      ReentrantLock guard = sessionLocks.computeIfAbsent(sessionId, id -> new ReentrantLock());
      guard.lock();
      // The previous holder may have removed this lock while we waited for it; if so, retry.
      if (guard.equals(sessionLocks.get(sessionId))) {
        return guard;
      }
      guard.unlock();
    }
  }

  private void unlockSession(UUID sessionId, ReentrantLock guard) {
    if (!connections.isTracked(sessionId)) {
      sessionLocks.remove(sessionId);
    }
    guard.unlock();
  }

  private List<SessionEventWatcher> buildWatchers(UUID sessionId, SessionHandle handle) {
    List<SessionEventWatcher> out = new ArrayList<>(3);
    if (props.alertPushEnabled()) {
      out.add(new AlertWatcher(sessionId, handle, locks, broadcaster, props.alertPollMs()));
    }
    if (props.consolePushEnabled()) {
      out.add(new BrowserLogDrain(sessionId, handle, locks, broadcaster, props.consolePollMs()));
    }
    if (props.navigationPushEnabled()) {
      out.add(
          new NavigationWatcher(sessionId, handle, locks, broadcaster, props.navigationPollMs()));
    }
    return out;
  }

  private boolean isAlive(UUID sessionId) {
    SessionHandle handle = registry.find(sessionId).orElse(null);
    return handle != null && !handle.isClosed();
  }

  private void stopWatchers(UUID sessionId) {
    SessionPoll poll = running.remove(sessionId);
    if (poll == null) {
      return;
    }
    poll.cancel();
    log.debug("ws watchers stopped session={}", sessionId);
  }

  /** Test/observability hook. */
  public boolean isWatching(UUID sessionId) {
    return running.containsKey(sessionId);
  }

  /** Test hook. */
  int sessionLockCount() {
    return sessionLocks.size();
  }
}
