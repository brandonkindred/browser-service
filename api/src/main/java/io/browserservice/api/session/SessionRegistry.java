package io.browserservice.api.session;

import io.browserservice.api.audit.AuditedRegistry;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionCapExceededException;
import io.browserservice.api.error.SessionNotFoundException;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-memory registry of live browser sessions for the current JVM.
 *
 * <p>State lives entirely on the heap: a {@link ConcurrentHashMap} of {@link ManagedSession}s plus
 * a {@link Semaphore} that enforces the per-pod concurrent-session cap. A {@link SessionHandle}
 * holds a live Selenium {@code WebDriver}, a {@link java.util.concurrent.locks.ReentrantLock}, and
 * other non-serializable references. None of this state is shared between pods.
 *
 * <p>The {@code UUID} lookups, {@link #snapshot()} and {@link #size()} serve {@code /v1}: they see
 * only {@link SessionHandle}s. {@link #register}, {@link #find(String, Class)}, {@link
 * #snapshotAll()}, {@link #claim} and {@link #remove(String)} work on any kind of session.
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
public class SessionRegistry {

  private final ConcurrentHashMap<String, ManagedSession> sessions = new ConcurrentHashMap<>();
  // Sessions that find() hides while their owner tries to release what they hold.
  private final Set<ManagedSession> claimed = ConcurrentHashMap.newKeySet();
  private final Semaphore capacity;
  private final int maxConcurrent;

  public SessionRegistry(EngineProperties props) {
    this.maxConcurrent = props.session().maxConcurrent();
    this.capacity = new Semaphore(this.maxConcurrent);
  }

  public void acquirePermit() {
    if (!capacity.tryAcquire()) {
      throw new SessionCapExceededException(maxConcurrent);
    }
  }

  public void releasePermit() {
    capacity.release();
  }

  @AuditedRegistry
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
    // Audited by remove(String), which this self-invocation is also intercepted by.
    return sessions.get(key) instanceof SessionHandle && remove(key);
  }

  /** Removes and closes a session of any kind, giving back its permit if this call closed it. */
  @AuditedRegistry
  public boolean remove(String key) {
    ManagedSession session = sessions.remove(key);
    if (session == null) {
      return false;
    }
    claimed.remove(session);
    boolean wasOpen = session.closeOnce();
    if (wasOpen) {
      capacity.release();
    }
    return wasOpen;
  }

  /** The number of open {@code /v1} sessions. */
  public int size() {
    return (int) snapshot().stream().filter(s -> !s.isClosed()).count();
  }

  public int availablePermits() {
    return capacity.availablePermits();
  }

  public int maxConcurrent() {
    return maxConcurrent;
  }
}
