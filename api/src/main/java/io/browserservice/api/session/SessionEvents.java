package io.browserservice.api.session;

import io.quarkus.arc.All;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tells every {@link SessionEndedListener} about an ended session. Only whoever ends sessions
 * publishes: {@link SessionLifecycle} for {@code /v1} and the WebDriver proxy for {@code /wd/hub}.
 */
@Singleton
public class SessionEvents {

  private static final Logger log = LoggerFactory.getLogger(SessionEvents.class);

  private final List<SessionEndedListener> listeners;

  /** Takes every listener bean. */
  @Inject
  public SessionEvents(@All List<SessionEndedListener> listeners) {
    this.listeners = List.copyOf(listeners);
  }

  /** Calls every listener, on this thread. */
  // An Error from one listener must not keep the event from the others, or fail the close.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public void publish(SessionEnded event) {
    for (SessionEndedListener listener : listeners) {
      try {
        listener.onSessionEnded(event);
      } catch (VirtualMachineError e) {
        throw e;
      } catch (Throwable e) {
        log.warn("listener failed on the end of session id={}", event.id(), e);
      }
    }
  }
}
