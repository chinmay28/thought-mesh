import type { PeerSyncState } from '../api/peer.ts';
import { describeSummary } from './syncSummary.ts';
import { formatDateTime } from './time.ts';

/** What the other Thought Mesh is called on screen. */
export function peerLabel(name: string): string {
  return name.trim() || 'the other Thought Mesh';
}

/** "pi’s", for a button; "the other Thought Mesh’s" where it gave no name. */
export function peerPossessive(name: string): string {
  return `${peerLabel(name)}’s`;
}

/** Whether a note changed on both servers is waiting to be asked about. */
export function conflictCount(state: PeerSyncState | null): number {
  return state?.conflicts.length ?? 0;
}

/**
 * The line shown on every other page while a conflict waits: the question is
 * asked of whoever opens Thought Mesh next, not of whoever happens to look at
 * the Sync page. "" when there is nothing to ask.
 */
export function conflictPrompt(state: PeerSyncState | null): string {
  const conflicts = state?.conflicts ?? [];
  if (conflicts.length === 0) return '';
  const names = Array.from(new Set(conflicts.map((c) => peerLabel(c.peer_name))));
  const other = names.length === 1 ? names[0]! : 'another Thought Mesh';
  const what =
    conflicts.length === 1
      ? 'A note was changed'
      : `${conflicts.length} notes were changed`;
  return `${what} here and on ${other} while they were apart. Choose which to keep`;
}

/** How the last call to the paired server went, in a sentence. */
export function describeStatus(state: PeerSyncState): { text: string; failed: boolean } {
  if (state.last_status === 'error') {
    const since = state.last_sync_at
      ? ` Last in step ${formatDateTime(state.last_sync_at)}.`
      : '';
    return {
      failed: true,
      text: `Can’t sync right now: ${state.last_error || 'unknown error'}.${since}`,
    };
  }
  if (!state.last_sync_at) return { failed: false, text: 'Not synced yet.' };
  const summary = state.last_result ? ` — ${describeSummary(state.last_result)}` : '';
  return { failed: false, text: `Last synced ${formatDateTime(state.last_sync_at)}${summary}.` };
}
