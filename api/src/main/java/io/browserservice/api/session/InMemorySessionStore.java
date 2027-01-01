package io.browserservice.api.session;

import io.quarkus.arc.DefaultBean;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Session metadata on the heap of this JVM: it is lost on restart and no other pod sees it. A
 * {@link DefaultBean}, so another {@link SessionStore} bean takes its place.
 */
@DefaultBean
@Singleton
public class InMemorySessionStore implements SessionStore {

  private final String pod;
  private final ConcurrentMap<UUID, Entry> sessions;
  private final ExpiredSessions expired;

  /** An empty store for this process. */
  public InMemorySessionStore() {
    this(
        UUID.randomUUID().toString(),
        new ConcurrentHashMap<>(),
        new ExpiredSessions(Clock.systemUTC()));
  }

  // Instances that share these stand in for pods that share a remote store, in tests.
  InMemorySessionStore(String pod, ConcurrentMap<UUID, Entry> sessions, ExpiredSessions expired) {
    this.pod = pod;
    this.sessions = sessions;
    this.expired = expired;
  }

  @Override
  public String podId() {
    return pod;
  }

  @Override
  public void insert(SessionRecord session) {
    if (sessions.putIfAbsent(session.id(), new Entry(session, pod)) != null) {
      throw new IllegalStateException("session " + session.id() + " is already stored");
    }
  }

  @Override
  public SessionLookup lookup(UUID id) {
    Entry entry = sessions.get(id);
    if (entry == null) {
      return expired.lookup(id);
    }
    return entry.pod().equals(pod)
        ? new SessionLookup.Held(entry.session())
        : new SessionLookup.HeldElsewhere(entry.session(), entry.pod());
  }

  @Override
  public List<SessionRecord> listByOwner(CallerId owner) {
    return sessions.values().stream()
        .map(Entry::session)
        .filter(s -> s.owner().equals(owner))
        .toList();
  }

  @Override
  public List<SessionRecord> listHeld() {
    return sessions.values().stream().filter(e -> e.pod().equals(pod)).map(Entry::session).toList();
  }

  @Override
  public Optional<SessionRecord> touch(UUID id, Instant at) {
    return update(id, s -> at.isAfter(s.lastUsedAt()) ? s.withLastUsedAt(at) : s);
  }

  @Override
  public Optional<SessionRecord> setAuditUrl(UUID id, String url) {
    return update(id, s -> s.withAuditUrl(url));
  }

  @Override
  public Optional<SessionRecord> close(UUID id) {
    return removeIf(id, s -> true, s -> {});
  }

  @Override
  public Optional<SessionRecord> closeIfExpired(UUID id, Instant now, boolean commandRunning) {
    return removeIf(
        id,
        s -> s.isExpired(now),
        s ->
            expired.remember(
                id,
                new SessionLookup.Expired(s.owner(), s.expiryReason(now, commandRunning), now)));
  }

  private Optional<SessionRecord> update(UUID id, UnaryOperator<SessionRecord> change) {
    Entry updated =
        sessions.computeIfPresent(
            id, (key, e) -> e.pod().equals(pod) ? new Entry(change.apply(e.session()), pod) : e);
    return Optional.ofNullable(updated).filter(e -> e.pod().equals(pod)).map(Entry::session);
  }

  // beforeRemoval runs while the record is still there, so no lookup finds neither.
  private Optional<SessionRecord> removeIf(
      UUID id, Predicate<SessionRecord> condition, Consumer<SessionRecord> beforeRemoval) {
    AtomicReference<SessionRecord> removed = new AtomicReference<>();
    sessions.computeIfPresent(
        id,
        (key, e) -> {
          if (e.pod().equals(pod) && condition.test(e.session())) {
            beforeRemoval.accept(e.session());
            removed.set(e.session());
            return null;
          }
          return e;
        });
    return Optional.ofNullable(removed.get());
  }

  record Entry(SessionRecord session, String pod) {}
}
