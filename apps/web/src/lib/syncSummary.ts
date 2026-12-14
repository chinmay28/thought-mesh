/** What one sync moved — the counts every kind of sync reports. */
export interface SyncCounts {
  uploaded: number;
  downloaded: number;
  deleted_local: number;
  deleted_remote: number;
  conflicts: number;
  failed: number;
}

/**
 * What a run did, in a sentence.
 *
 * "Everything was already in step" is the healthy outcome on a schedule and
 * deserves saying plainly — a bare "0 uploaded, 0 downloaded" reads like a
 * failure, which is exactly what it isn't.
 */
export function describeSummary(summary: SyncCounts): string {
  const parts: string[] = [];
  if (summary.uploaded > 0) parts.push(`${summary.uploaded} up`);
  if (summary.downloaded > 0) parts.push(`${summary.downloaded} down`);
  const deleted = summary.deleted_local + summary.deleted_remote;
  if (deleted > 0) parts.push(`${deleted} deleted`);
  if (summary.failed > 0) parts.push(`${summary.failed} failed`);
  if (summary.conflicts > 0) {
    parts.push(`${summary.conflicts} needing a decision`);
  }
  return parts.length === 0 ? 'everything was already in step' : parts.join(', ');
}
