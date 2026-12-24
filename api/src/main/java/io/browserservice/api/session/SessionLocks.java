package io.browserservice.api.session;

import io.browserservice.api.audit.AuditContext;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionBusyException;
import jakarta.inject.Singleton;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Singleton
public class SessionLocks {

  private final long lockAcquireTimeoutMs;

  public SessionLocks(EngineProperties props) {
    this.lockAcquireTimeoutMs = props.session().lockAcquireTimeoutMs();
  }

  public <T> T doWithLock(SessionHandle handle, SessionWork<T> work) {
    boolean locked = false;
    try {
      locked = handle.binding().lock().tryLock(lockAcquireTimeoutMs, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SessionBusyException(handle.id());
    }
    if (!locked) {
      throw new SessionBusyException(handle.id());
    }
    try {
      // Single, authoritative idle-refresh site. Do not add another anywhere.
      handle.touch();
      return work.execute(handle);
    } finally {
      AuditContext.observeUrl(handle.auditUrl());
      handle.binding().lock().unlock();
    }
  }

  public void doWithLockVoid(SessionHandle handle, VoidSessionWork work) {
    doWithLock(
        handle,
        h -> {
          work.execute(h);
          return null;
        });
  }

  /**
   * Runs {@code work} under the session lock only if no one else wants it: for server-driven
   * background observers (the WS event watchers). Never waits. Returns {@link Optional#empty()},
   * without running {@code work}, when the lock is held or other threads are queued for it, so that
   * background polling yields to user commands.
   *
   * <p>Critically, this variant does <strong>not</strong> call {@link SessionHandle#touch()}.
   * Watcher polling must not refresh idle TTL: only real user operations keep a session alive.
   */
  public <T> Optional<T> tryDoWithLock(SessionHandle handle, SessionWork<T> work) {
    ReentrantLock lock = handle.binding().lock();
    // The untimed tryLock() barges past queued threads, so look at the queue first.
    if (lock.isLocked() || lock.hasQueuedThreads() || !lock.tryLock()) {
      return Optional.empty();
    }
    try {
      // A command may have queued between the check above and the acquisition.
      if (lock.hasQueuedThreads()) {
        return Optional.empty();
      }
      return Optional.ofNullable(work.execute(handle));
    } finally {
      lock.unlock();
    }
  }

  @FunctionalInterface
  public interface SessionWork<T> {
    T execute(SessionHandle handle);
  }

  @FunctionalInterface
  public interface VoidSessionWork {
    void execute(SessionHandle handle);
  }
}
