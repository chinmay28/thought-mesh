import { describe, expect, it } from 'vitest';
import type { PeerConflict, PeerSyncState } from '../api/peer.ts';
import { conflictPrompt, describeStatus, peerLabel, peerPossessive } from './peerSync.ts';
import { describeSummary } from './syncSummary.ts';

function conflict(over: Partial<PeerConflict> = {}): PeerConflict {
  return {
    path: 'Idea.md',
    local_hash: 'a',
    remote_hash: 'b',
    remote_rev: 'b',
    base_hash: 'c',
    local_size: 1,
    remote_size: 1,
    local_missing: 0,
    remote_missing: 0,
    mergeable: 1,
    has_base: 1,
    detected_at: '2026-08-23T12:00:00.000+00:00',
    peer_id: 'p1',
    peer_name: 'pi',
    origin: 'outgoing',
    ...over,
  };
}

function state(over: Partial<PeerSyncState> = {}): PeerSyncState {
  return {
    instance_id: 'me',
    name: 'laptop',
    paired: 1,
    peer_url: 'http://pi.local:8881',
    peer_name: 'pi',
    syncing: 0,
    interval_seconds: 30,
    last_sync_at: '',
    last_status: '',
    last_error: '',
    last_result: null,
    callers: [],
    conflicts: [],
    pending_decisions: 0,
    ...over,
  };
}

describe('peerLabel', () => {
  it('uses the name the other server gave, and says something where it gave none', () => {
    expect(peerLabel('pi')).toBe('pi');
    expect(peerLabel('  ')).toBe('the other Thought Mesh');
    expect(peerPossessive('pi')).toBe('pi’s');
    expect(peerPossessive('')).toBe('the other Thought Mesh’s');
  });
});

describe('conflictPrompt', () => {
  it('says nothing when there is nothing to ask', () => {
    expect(conflictPrompt(null)).toBe('');
    expect(conflictPrompt(state())).toBe('');
  });

  it('asks about one note, naming the other server', () => {
    expect(conflictPrompt(state({ conflicts: [conflict()] }))).toBe(
      'A note was changed here and on pi while they were apart. Choose which to keep',
    );
  });

  it('counts several, and does not name one server when there are two', () => {
    expect(
      conflictPrompt(state({ conflicts: [conflict(), conflict({ path: 'Other.md' })] })),
    ).toBe('2 notes were changed here and on pi while they were apart. Choose which to keep');
    expect(
      conflictPrompt(
        state({
          conflicts: [conflict(), conflict({ path: 'Other.md', peer_id: 'p2', peer_name: 'phone' })],
        }),
      ),
    ).toBe(
      '2 notes were changed here and on another Thought Mesh while they were apart. Choose which to keep',
    );
  });
});

describe('describeStatus', () => {
  it('says so before the first sync', () => {
    expect(describeStatus(state())).toEqual({ failed: false, text: 'Not synced yet.' });
  });

  // The other server being off is the ordinary case; the line says why and
  // when the two were last in step, rather than only that something failed.
  it('reports a failure with its reason', () => {
    const status = describeStatus(
      state({ last_status: 'error', last_error: 'pi: could not reach it', last_sync_at: '' }),
    );
    expect(status.failed).toBe(true);
    expect(status.text).toBe('Can’t sync right now: pi: could not reach it.');
    expect(
      describeStatus(
        state({
          last_status: 'error',
          last_error: 'down',
          last_sync_at: '2026-08-23T12:00:00.000+00:00',
        }),
      ).text,
    ).toMatch(/^Can’t sync right now: down\. Last in step /);
  });

  it('says what the last sync moved', () => {
    const status = describeStatus(
      state({
        last_status: 'ok',
        last_sync_at: '2026-08-23T12:00:00.000+00:00',
        last_result: {
          uploaded: 2,
          downloaded: 1,
          deleted_local: 0,
          deleted_remote: 1,
          unchanged: 40,
          conflicts: 0,
          failed: 0,
        },
      }),
    );
    expect(status.failed).toBe(false);
    expect(status.text).toMatch(/^Last synced .+ — 2 up, 1 down, 1 deleted\.$/);
  });
});

describe('describeSummary', () => {
  const none = {
    uploaded: 0,
    downloaded: 0,
    deleted_local: 0,
    deleted_remote: 0,
    conflicts: 0,
    failed: 0,
  };

  it('says plainly that nothing needed doing', () => {
    expect(describeSummary(none)).toBe('everything was already in step');
  });

  it('lists what moved', () => {
    expect(
      describeSummary({ ...none, uploaded: 3, deleted_local: 1, deleted_remote: 1, conflicts: 2, failed: 1 }),
    ).toBe('3 up, 2 deleted, 1 failed, 2 needing a decision');
  });
});
