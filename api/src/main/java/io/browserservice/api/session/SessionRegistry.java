package io.browserservice.api.session;

import com.looksee.browser.TouchDriver;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionCapExceededException;
import io.browserservice.api.error.SessionNotFoundException;
import io.quarkus.runtime.Startup;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * In-memory registry of the live browser drivers of the current JVM. The metadata of {@code /v1}
 * sessions is in {@link SessionStore}; {@link SessionLifecycle} keeps the two in step.
 *
 * <p>State lives entirely on the heap: a {@link ConcurrentHashMap} of {@link ManagedSession}s plus
 * two {@link Semaphore}s that enforce the per-pod concurrent-session limits. A {@link
 * SessionHandle} holds a live Selenium {@code WebDriver}, a {@link
 * java.util.concurrent.locks.ReentrantLock}, and other non-serializable references. None of this
 * state is shared between pods.
 *
 * <p>The {@code UUID} lookups, {@link #snapshot()} and {@link #size()} serve {@code /v1}: they see
 * only {@link SessionHandle}s. {@link #register}, {@link #find(String, Class)}, {@link
 * #snapshotAll()}, {@link #claim} and {@link #remove(String)} work on any kind of session.
 *
 * <p><b>Limits.</b> Sessions that run on the Selenium replicas ({@code /wd/hub}, and {@code /v1}
 * desktop sessions unless BrowserStack is in use) are limited to what the {@link GridPool} holds,
 * or to {@code browserservice.session.max-concurrent} if that is lower. Mobile and BrowserStack
 * sessions run elsewhere, and are limited by {@code max-concurrent-remote}.
 *
 * <p><b>Single-pod constraint.</b> Because session state is per-JVM, the service MUST run with
 * exactly one Cloud Run instance — neither horizontal scale-out ({@code max_instances > 1}) nor
 * scale-to-zero ({@code min_instances = 0}) is safe. With {@code max_instances > 1}, follow-up
 * requests ({@code /sessions/{id}/navigate}, screenshot, close, …) routed by the load balancer to a
 * different pod fail with {@code SessionNotFoundException}. With {@code min_instances = 0}, the JVM
 * (and this map) is discarded between requests, so a follow-up call cold-starts a fresh instance
 * with an empty registry — same failure mode. Both bounds are pinned at the infrastructure layer by
 * Terraform validations on {@code browser_service_min_instances} and {@code
 * browser_service_max_instances} ({@code terraform/variables.tf}).
 *
 * <p><b>Deploy-window caveat.</b> The Terraform pin is revision-scoped — those Knative autoscaling
 * annotations cap each revision, not the service as a whole. During a rolling deploy (and any
 * future canary traffic split), two revisions briefly run in parallel, each with its own JVM and
 * its own {@code SessionRegistry}. Sessions created against the outgoing revision will 404 once
 * traffic shifts to the new revision; the reaper TTL eventually reclaims them. This window is
 * bounded by deploy duration and is accepted as a known limitation of Phase 0 — closing it requires
 * the Redis-backed registry (R10 Phase 1).
 *
 * <p>Lifting this constraint is tracked by issue #119 (R10 Phase 1): externalize the registry to
 * Redis and either route by session-affinity or broker WebDriver access via Selenium Grid. See
 * {@code docs/capacity.md} for the operator-facing summary.
 */
@Singleton
@Startup
public class SessionRegistry {

  private static final Logger log = LoggerFactory.getLogger(SessionRegistry.class);

  private final ConcurrentHashMap<String, ManagedSession> sessions = new ConcurrentHashMap<>();
  // Sessions that find() hides while their owner tries to release what they hold.
  private final Set<ManagedSession> claimed = ConcurrentHashMap.newKeySet();
  private final Limit grid;
  private final Limit remote;
  private final boolean desktopIsRemote;

  /** Takes the limits from configuration, holding the grid limit to the pool's capacity. */
  @Inject
  public SessionRegistry(EngineProperties props, GridPool pool) {
    this(
        gridLimit(props.session().maxConcurrent(), pool.totalCapacity()),
        props.session().maxConcurrentRemote(),
        props.browserstack() != null && props.browserstack().inUse());
  }

  SessionRegistry(int gridLimit, int remoteLimit, boolean desktopIsRemote) {
    this.grid = new Limit(gridLimit);
    this.remote = new Limit(remoteLimit);
    this.desktopIsRemote = desktopIsRemote;
  }

  private static int gridLimit(Integer configured, int poolCapacity) {
    if (configured == null) {
      return poolCapacity;
    }
    if (configured > poolCapacity) {
      log.warn(
          "browserservice.session.max-concurrent is {} but the Selenium pool holds only {};"
              + " using {}",
          configured,
          poolCapacity,
          poolCapacity);
      return poolCapacity;
    }
    return configured;
  }

  /** Takes a permit for a session on the Selenium replicas. */
  public void acquirePermit() {
    grid.acquire();
  }

  /** Takes a permit for a {@code /v1} session with this browser. */
  public void acquirePermit(BrowserType type) {
    limitFor(type.isMobile()).acquire();
  }

  /** Gives back a permit taken by {@link #acquirePermit()}. */
  public void releasePermit() {
    grid.permits.release();
  }

  /** Gives back a permit taken by {@link #acquirePermit(BrowserType)}. */
  public void releasePermit(BrowserType type) {
    limitFor(type.isMobile()).permits.release();
  }

  private Limit limitFor(boolean mobile) {
    return mobile || desktopIsRemote ? remote : grid;
  }

  public void register(ManagedSession session) {
    sessions.put(session.key(), session);
  }

  /** The open {@code /v1} session with this id. */
  public SessionHandle get(UUID id) {
    return find(id).orElseThrow(() -> new SessionNotFoundException(id));
  }

  /** The open {@code /v1} session with this id, if there is one. */
  public Optional<SessionHandle> find(UUID id) {
    return find(id.toString(), SessionHandle.class);
  }

  /** The open, unclaimed session of this type filed under {@code key}, if there is one. */
  public <S extends ManagedSession> Optional<S> find(String key, Class<S> type) {
    ManagedSession session = sessions.get(key);
    if (!type.isInstance(session) || session.isClosed() || claimed.contains(session)) {
      return Optional.empty();
    }
    return Optional.of(type.cast(session));
  }

  /** The {@code /v1} sessions. */
  public List<SessionHandle> snapshot() {
    return sessions.values().stream()
        .filter(SessionHandle.class::isInstance)
        .map(SessionHandle.class::cast)
        .toList();
  }

  /** The {@code /wd/hub} sessions, including those claimed for a close. */
  public List<ProxySession> proxySessions() {
    return sessions.values().stream()
        .filter(ProxySession.class::isInstance)
        .map(ProxySession.class::cast)
        .filter(s -> !s.isClosed())
        .toList();
  }

  /** Every session, of any kind. */
  public List<ManagedSession> snapshotAll() {
    return List.copyOf(sessions.values());
  }

  /**
   * Claims a registered session for a close that may not succeed, such as deleting a browser that
   * another server holds. Until {@link #unclaim}, {@link #find(String, Class)} does not return it,
   * so nothing new uses it, but it stays registered and keeps its permit and whatever it holds.
   * {@link #remove(String)} still closes it, and that is never undone by a later unclaim.
   *
   * @return {@code false} if the session is closed, not registered or already claimed
   */
  public boolean claim(ManagedSession session) {
    AtomicBoolean won = new AtomicBoolean();
    // Atomic against remove, so no claim is left behind for a session that has gone.
    sessions.computeIfPresent(
        session.key(),
        (key, current) -> {
          if (current.equals(session) && !session.isClosed()) {
            won.set(claimed.add(session));
          }
          return current;
        });
    return won.get();
  }

  /** Gives up a claim. Only for whoever made it. Does nothing if the session has been removed. */
  public void unclaim(ManagedSession session) {
    claimed.remove(session);
  }

  /** Removes and closes a {@code /v1} session. Leaves any other kind of session alone. */
  public boolean remove(UUID id) {
    String key = id.toString();
    return sessions.get(key) instanceof SessionHandle && remove(key);
  }

  /** Removes and closes a session of any kind, giving back its permit if this call closed it. */
  public boolean remove(String key) {
    ManagedSession session = sessions.remove(key);
    if (session == null) {
      return false;
    }
    claimed.remove(session);
    boolean wasOpen = !session.isClosed();
    try {
      // False if another thread closed it in the meantime.
      wasOpen = session.closeOnce();
    } finally {
      // Also if closing threw an Error, which would otherwise keep the permit until restart.
      if (wasOpen) {
        Limit limit =
            session instanceof SessionHandle handle
                ? limitFor(handle.binding().ops() instanceof TouchDriver)
                : grid;
        limit.permits.release();
      }
    }
    return wasOpen;
  }

  /** The number of open {@code /v1} sessions. */
  public int size() {
    return (int) snapshot().stream().filter(s -> !s.isClosed()).count();
  }

  /** Free permits for sessions on the Selenium replicas. */
  public int availablePermits() {
    return grid.permits.availablePermits();
  }

  /** The limit on sessions on the Selenium replicas. */
  public int maxConcurrent() {
    return grid.max;
  }

  private static final class Limit {

    private final int max;
    private final Semaphore permits;

    Limit(int max) {
      this.max = max;
      this.permits = new Semaphore(max);
    }

    void acquire() {
      if (!permits.tryAcquire()) {
        throw new SessionCapExceededException(max);
      }
    }
  }
}
