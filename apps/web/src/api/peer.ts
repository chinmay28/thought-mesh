import { ApiError } from './client.ts';
import type {
  CloudConflict,
  CloudConflictDetail,
  CloudResolution,
  CloudRunSummary,
} from './cloud.ts';

/**
 * Typed client for syncing this server with another Thought Mesh.
 *
 * Like cloud sync, none of it happens in the browser: the pairing, the calls
 * to the other server and the comparison all belong to this one. The shapes
 * mirror the REST API exactly (snake_case, 0|1 flags, "" and [] rather than
 * nulls); the contract is pinned server-side by
 * server/internal/api/peer_test.go.
 */

/** Another Thought Mesh that calls this one. */
export interface PeerCaller {
  id: string;
  name: string;
  /** Its last call since this server started; "" if none yet. */
  last_seen_at: string;
  /** How many of its conflicts are waiting here. */
  conflicts: number;
}

/**
 * One note both servers changed while out of touch.
 *
 * It is always described from the server being looked at: `local_*` is here,
 * `remote_*` is the other one — whichever of the two found it.
 */
export interface PeerConflict extends CloudConflict {
  /** Which other server this is a conflict with. */
  peer_id: string;
  peer_name: string;
  /** "outgoing" when this server's own calls found it, "incoming" when a
   * server that calls this one reported it. */
  origin: 'outgoing' | 'incoming';
}

/** Both versions of a contested note, and a merge of them. */
export interface PeerConflictDetail extends CloudConflictDetail {
  peer_id: string;
  peer_name: string;
  origin: 'outgoing' | 'incoming';
}

/** Where syncing with another Thought Mesh stands. */
export interface PeerSyncState {
  instance_id: string;
  /** What this server calls itself to the other. */
  name: string;
  /** 1 when this server calls another; `peer_url` is where. A server that is
   * only called by another is 0 here and lists it under `callers`. */
  paired: 0 | 1;
  peer_url: string;
  peer_name: string;
  /** 1 while a run is under way. */
  syncing: 0 | 1;
  /** How often the paired server is called. */
  interval_seconds: number;
  /** The last call from here that got through; "" before the first. */
  last_sync_at: string;
  last_status: 'ok' | 'error' | '';
  /** Why the last call from here failed; "" once one has worked. */
  last_error: string;
  last_result: CloudRunSummary | null;
  callers: PeerCaller[];
  /** The notes waiting on a decision, whichever side found them. */
  conflicts: PeerConflict[];
  /** Conflicts decided here that the calling server has yet to collect. */
  pending_decisions: number;
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const init: RequestInit = { method };
  if (body !== undefined) {
    init.headers = { 'Content-Type': 'application/json' };
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`/api/peer${path}`, init);
  const text = await res.text();
  let data: unknown;
  try {
    data = text ? (JSON.parse(text) as unknown) : undefined;
  } catch {
    // Not this API answering (a proxy's error page, say).
    throw new ApiError(res.status, `request failed (${res.status})`);
  }
  if (!res.ok) {
    const message =
      data && typeof data === 'object' && 'error' in data
        ? String((data as { error: unknown }).error)
        : `request failed (${res.status})`;
    throw new ApiError(res.status, message);
  }
  return data as T;
}

/**
 * Read where syncing stands.
 *
 * A server that can't sync with another doesn't register these routes, so a
 * 404 means "not here" — the caller gets `null` and shows nothing.
 */
export async function fetchPeerSync(): Promise<PeerSyncState | null> {
  try {
    return await request<PeerSyncState>('GET', '/sync');
  } catch (err) {
    if (err instanceof ApiError && err.status === 404) return null;
    throw err;
  }
}

/**
 * Point this server at another, by address — a name, an IP, with or without a
 * port ("pi.local", "192.168.1.5:8881"). Answers once the other has been
 * reached and a first sync attempted; an address nothing answers at is an
 * error and no pairing.
 */
export function pairPeer(address: string): Promise<PeerSyncState> {
  return request('PUT', '/sync/peer', { address });
}

/** Stop calling the other server. Both keep everything they hold. */
export function unpairPeer(): Promise<PeerSyncState> {
  return request('DELETE', '/sync/peer');
}

/** Sync now rather than at the next interval. */
export function runPeerSync(): Promise<PeerSyncState> {
  return request('POST', '/sync/run');
}

/** Both versions of one contested note, plus a merge of them. */
export function getPeerConflict(conflict: {
  path: string;
  peer_id: string;
}): Promise<PeerConflictDetail> {
  const encoded = conflict.path.split('/').map(encodeURIComponent).join('/');
  return request(
    'GET',
    `/sync/conflicts/${encoded}?peer_id=${encodeURIComponent(conflict.peer_id)}`,
  );
}

/**
 * Settle one conflict: keep this server's version, take the other's, or save
 * a merged text (`content`) for both.
 *
 * The decision is recorded here and carried out the next time the two are in
 * touch — at once if the other is there. It can be taken on either server.
 */
export function resolvePeerConflict(
  conflict: { path: string; peer_id: string },
  resolution: CloudResolution,
  content?: string,
): Promise<PeerSyncState> {
  return request('POST', '/sync/resolve', {
    path: conflict.path,
    peer_id: conflict.peer_id,
    resolution,
    content: content ?? '',
  });
}

/** Drop what is held for a server that used to call this one. */
export function forgetPeerCaller(id: string): Promise<PeerSyncState> {
  return request('DELETE', `/sync/callers/${encodeURIComponent(id)}`);
}
