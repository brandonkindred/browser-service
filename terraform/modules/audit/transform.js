// Pub/Sub message transform: turns a Cloud Logging LogEntry into one flat row of
// the session_events table. A message it can't parse ends up in the dead letter.
function toRow(message, metadata) {
  const entry = JSON.parse(message.data);
  const event = entry.jsonPayload || {};
  const row = { timestamp: event.event_time, insert_id: entry.insertId };
  const columns = [
    'event_type', 'action', 'outcome', 'reason', 'caller_id', 'tenant_id', 'session_id',
    'jti', 'client_ip', 'forwarded_for', 'target_url', 'request_id',
  ];
  for (const column of columns) {
    // Absent and null both mean unknown.
    row[column] = event[column] === undefined ? null : event[column];
  }
  message.data = JSON.stringify(row);
  return message;
}
