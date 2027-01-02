package io.browserservice.api.session;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The only way to the metadata of sessions, of either {@link SessionKind}. Drivers, locks and
 * element handles are not stored here: they stay on the pod that owns them, in {@link
 * SessionRegistry}.
 *
 * <p>One instance acts for one pod, named by {@link #podId()}. A session is <em>held</em> by the
 * pod that inserted it, because only that pod has its driver. Any pod may read a session; only the
 * holder's mutators change it, and elsewhere they do nothing and return empty.
 *
 * <p>Every implementation must honour the following, which {@code SessionStoreContractTest} checks
 * as far as a test can:
 *
 * <ul>
 *   <li>Each method is atomic on its own. Callers hold no lock around calls and never read, change
 *       and write back a record.
 *   <li>A record returned is a snapshot. It does not follow later changes, and need not be the same
 *       instance twice.
 *   <li>A closed session is gone. No later call, {@link #touch} included, may bring it back.
 *   <li>A session removed by {@link #closeIfExpired} is then looked up as {@link
 *       SessionLookup.Expired} on every pod, for as long and for as many sessions as the store
 *       chooses, both limited. One removed by {@link #close} is {@link SessionLookup.Missing}.
 *   <li>Of concurrent {@link #close} and {@link #closeIfExpired} calls for one session, at most one
 *       gets the record. That caller tears the session down and records why.
 *   <li>A failure to reach the store is thrown, never reported as a missing session: the reaper
 *       closes the browsers of sessions that are missing.
 *   <li>{@link SessionRecord#auditUrl()} can carry credentials, so it is never logged.
 * </ul>
 */
public interface SessionStore {

  /** The id of the pod this instance acts for. Differs between processes and restarts. */
  String podId();

  /**
   * Stores a new session, held by this pod.
   *
   * @throws IllegalStateException if a session with this id is already stored
   */
  void insert(SessionRecord session);

  /**
   * Finds a session on any pod, telling apart an unknown id from one another pod holds and from one
   * that recently expired.
   */
  SessionLookup lookup(UUID id);

  /** The caller's sessions on every pod, in no particular order. */
  List<SessionRecord> listByOwner(CallerId owner);

  /** The sessions this pod holds, in no particular order. */
  List<SessionRecord> listHeld();

  /**
   * Moves the idle clock of a session this pod holds forward to {@code at}, never back.
   *
   * @return the record after the change, or empty if this pod holds no such session
   */
  Optional<SessionRecord> touch(UUID id, Instant at);

  /**
   * Remembers the last URL requested through navigate, for the audit trail.
   *
   * @return the record after the change, or empty if this pod holds no such session
   */
  Optional<SessionRecord> setAuditUrl(UUID id, String url);

  /**
   * Removes a session this pod holds.
   *
   * @return the final record for the one call that removed it, empty otherwise
   */
  Optional<SessionRecord> close(UUID id);

  /**
   * As {@link #close}, but only if the session {@linkplain SessionRecord#isExpired is expired} at
   * {@code now}, and remembering that it expired. The check and the removal are one step, so a
   * concurrent {@link #touch} either keeps the session or finds it gone.
   *
   * @param commandRunning whether a command was running, which leaves only the absolute limit to
   *     have ended the session
   */
  Optional<SessionRecord> closeIfExpired(UUID id, Instant now, boolean commandRunning);
}
