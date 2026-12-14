import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import type { CloudResolution } from '../api/cloud.ts';
import {
  fetchPeerSync,
  forgetPeerCaller,
  getPeerConflict,
  pairPeer,
  resolvePeerConflict,
  runPeerSync,
  unpairPeer,
  type PeerCaller,
  type PeerConflict,
  type PeerSyncState,
} from '../api/peer.ts';
import { conflictPrompt, describeStatus, peerLabel, peerPossessive } from '../lib/peerSync.ts';
import { formatDateTime } from '../lib/time.ts';
import { ConflictSection, type ConflictSource } from './SyncConflicts.tsx';

/** How often the page asks the server where things stand. The server itself
 * calls its peer on its own clock; this only keeps the screen honest. */
const REFRESH_MS = 15_000;

/** How a conflict with another Thought Mesh is worded, and where its other
 * version is read from. */
const PEER_CONFLICTS: ConflictSource<PeerConflict> = {
  keyOf: (conflict) => `${conflict.peer_id}\n${conflict.path}`,
  there: (conflict) => `on ${peerLabel(conflict.peer_name)}`,
  theirs: (conflict) => peerPossessive(conflict.peer_name),
  load: (conflict) => getPeerConflict(conflict),
};

/** What each resolution did, for the confirmation line. */
function settled(conflict: PeerConflict, resolution: CloudResolution): string {
  const other = peerLabel(conflict.peer_name);
  const which =
    resolution === 'keep_local'
      ? 'this server’s version wins'
      : resolution === 'keep_remote'
        ? `${peerPossessive(conflict.peer_name)} version wins`
        : 'the merged version wins';
  // A conflict the other server found is carried out by the other server, the
  // next time it calls: nothing here can reach it.
  return conflict.origin === 'incoming'
    ? `${conflict.path} settled — ${which}. ${other} picks that up the next time it calls.`
    : `${conflict.path} settled — ${which} on both.`;
}

/**
 * Sync with another Thought Mesh: pair by address, see how it is going, and
 * settle what changed on both.
 *
 * Either of the two servers is given the other's address; the one that was
 * not shows who has been calling it. Each is whole by itself — it keeps
 * working while the other is off and catches up when it is back — so nothing
 * here is a setting the notes depend on.
 *
 * The server does all of it; this is a surface over `/api/peer/sync`. On a
 * server without those routes it renders nothing.
 */
export function PeerSync({ onChanged }: { onChanged?: () => void }) {
  const [state, setState] = useState<PeerSyncState | null>(null);
  const [address, setAddress] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [openConflict, setOpenConflict] = useState<string | null>(null);
  // A refresh that lands while an action is in flight would put the old
  // state back on screen over the action's answer.
  const busyRef = useRef(false);

  const load = useCallback(async () => {
    try {
      const next = await fetchPeerSync();
      if (!busyRef.current) setState(next);
    } catch {
      // The connectivity banner already says the server can't be reached.
    }
  }, []);

  useEffect(() => {
    void load();
    const timer = window.setInterval(() => void load(), REFRESH_MS);
    return () => window.clearInterval(timer);
  }, [load]);

  async function run(key: string, action: () => Promise<void>) {
    setBusy(key);
    busyRef.current = true;
    setError(null);
    setMessage(null);
    try {
      await action();
      onChanged?.();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      busyRef.current = false;
      setBusy(null);
      // A failed run still records its outcome; show it.
      void load();
    }
  }

  function pair(event: FormEvent) {
    event.preventDefault();
    const typed = address.trim();
    if (typed === '') return;
    return run('pair', async () => {
      const next = await pairPeer(typed);
      setState(next);
      setAddress('');
      setMessage(
        next.last_status === 'error'
          ? `Paired with ${peerLabel(next.peer_name)}, but the first sync did not finish.`
          : `Now syncing with ${peerLabel(next.peer_name)}. Both hold everything either had; ` +
              `nothing was deleted for being on only one.`,
      );
    });
  }

  function stop() {
    if (!state) return;
    if (
      !window.confirm(
        `Stop syncing with ${peerLabel(state.peer_name)}?\n\n` +
          'Both keep every note they hold now; changes made from here on stay ' +
          'where they are made.',
      )
    ) {
      return;
    }
    return run('stop', async () => {
      setState(await unpairPeer());
      setOpenConflict(null);
      setMessage('Stopped syncing. Nothing was removed from either.');
    });
  }

  function syncNow() {
    return run('run', async () => {
      const next = await runPeerSync();
      setState(next);
      setMessage(describeStatus(next).text);
    });
  }

  function resolve(conflict: PeerConflict, resolution: CloudResolution, content?: string) {
    return run('resolve', async () => {
      setState(await resolvePeerConflict(conflict, resolution, content));
      setOpenConflict(null);
      setMessage(settled(conflict, resolution));
    });
  }

  function forget(caller: PeerCaller) {
    if (
      !window.confirm(
        `Forget ${peerLabel(caller.name)}?\n\n` +
          'This only drops what this server was holding for it — the conflicts ' +
          'it reported and any answers it never collected. If it calls again ' +
          'it is listed again.',
      )
    ) {
      return;
    }
    return run(`forget:${caller.id}`, async () => {
      setState(await forgetPeerCaller(caller.id));
    });
  }

  if (state === null) return null;

  const paired = state.paired === 1;
  const other = peerLabel(state.peer_name);
  const status = describeStatus(state);

  return (
    <section className="peer" aria-label="Sync with another Thought Mesh">
      <h2 className="section-title">With another Thought Mesh</h2>

      {/* Above everything else, because it's the only thing here that is
          actively not in step until someone acts on it. */}
      {state.conflicts.length > 0 && (
        <ConflictSection
          conflicts={state.conflicts}
          source={PEER_CONFLICTS}
          intro={
            <>
              These changed here <em>and</em> on the other Thought Mesh while
              the two were out of touch. Nothing has been overwritten — both
              versions are exactly where they were, and syncing skips them
              until you choose, here or there.
            </>
          }
          openKey={openConflict}
          busy={busy !== null}
          onOpen={setOpenConflict}
          onResolve={(conflict, resolution, content) => void resolve(conflict, resolution, content)}
          onError={setError}
        />
      )}

      {paired ? (
        <div className="cloud">
          <div className="cloud__account">
            <div>
              <span className="cloud__account-name">{other}</span>
              <span className="muted peer__address">{state.peer_url}</span>
            </div>
            <button
              type="button"
              className="btn btn--small"
              disabled={busy !== null}
              onClick={() => void stop()}
            >
              Stop syncing
            </button>
          </div>
          <p className="muted">
            This vault and {other}’s are kept the same: notes, folders and
            attachments. Each carries on by itself while the other is off, and
            they catch up when it is back.
          </p>
          <div className="cloud__status" role="status">
            <p className={status.failed ? 'cloud__error' : 'muted'}>{status.text}</p>
          </div>
          <div className="form__actions">
            <button
              type="button"
              className="btn btn--primary"
              disabled={busy !== null}
              onClick={() => void syncNow()}
            >
              {busy === 'run' || state.syncing === 1 ? 'Syncing…' : 'Sync now'}
            </button>
          </div>
        </div>
      ) : (
        <form className="cloud" onSubmit={(event) => void pair(event)}>
          <p className="muted">
            {state.callers.length > 0
              ? 'Another Thought Mesh calls this one, so there is nothing to set ' +
                'here — though this one can call another as well.'
              : 'Keep this vault and another Thought Mesh’s the same — one on a ' +
                'Pi and one on a phone, say. Each works by itself while the other ' +
                'is off, and they catch up when it is back. Set it on either one; ' +
                'the other needs nothing.'}
          </p>
          <label className="field">
            <span className="field__label">The other Thought Mesh’s address</span>
            <input
              className="field__input"
              value={address}
              onChange={(event) => setAddress(event.target.value)}
              placeholder="pi.local or 192.168.1.5:8881"
              autoCapitalize="none"
              autoCorrect="off"
              spellCheck={false}
              inputMode="url"
            />
            <span className="field__hint">
              A name or an IP address; the port is 8881 unless you give one. Both
              vaults are merged at the first sync: what only one has is copied to
              the other, and a note they hold differently is asked about.
            </span>
          </label>
          <div className="form__actions">
            <button
              type="submit"
              className="btn btn--primary"
              disabled={busy !== null || address.trim() === ''}
            >
              {busy === 'pair' ? 'Syncing…' : 'Sync with it'}
            </button>
          </div>
        </form>
      )}

      {state.callers.length > 0 && (
        <ul className="peer__callers" aria-label="Thought Meshes that call this one">
          {state.callers.map((caller) => (
            <li key={caller.id} className="peer__caller">
              <span>
                <strong>{peerLabel(caller.name)}</strong> syncs with this one
                <span className="muted">
                  {caller.last_seen_at
                    ? ` — last heard from ${formatDateTime(caller.last_seen_at)}`
                    : ' — not heard from since this server started'}
                </span>
              </span>
              <button
                type="button"
                className="btn btn--small btn--ghost"
                disabled={busy !== null}
                onClick={() => void forget(caller)}
              >
                Forget
              </button>
            </li>
          ))}
        </ul>
      )}

      {state.pending_decisions > 0 && (
        <p className="muted" role="status">
          {state.pending_decisions === 1
            ? 'One decision made here is'
            : `${state.pending_decisions} decisions made here are`}{' '}
          waiting for the other Thought Mesh to call and pick{' '}
          {state.pending_decisions === 1 ? 'it' : 'them'} up.
        </p>
      )}

      {message && <p className="cloud__ok">{message}</p>}
      {error && <p className="cloud__error">{error}</p>}
    </section>
  );
}

/**
 * The prompt shown at the top of every other page while a conflict with
 * another Thought Mesh is waiting. A note changed in two places is a question
 * for whoever opens the app next — on either server — not something to be
 * found by visiting the Sync page.
 *
 * It shows nothing when there is nothing to ask, on a server that doesn't
 * sync with another, and on the Sync page itself, where the question is
 * already on screen.
 */
export function PeerConflictPrompt() {
  const { pathname } = useLocation();
  const [state, setState] = useState<PeerSyncState | null>(null);

  useEffect(() => {
    let cancelled = false;
    const load = () => {
      fetchPeerSync().then(
        (next) => {
          if (!cancelled) setState(next);
        },
        () => {
          // Unreachable: the connectivity banner covers it.
        },
      );
    };
    load();
    const timer = window.setInterval(load, REFRESH_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
    // Asked again on every navigation, so settling a conflict on the Sync page
    // and leaving it does not leave a stale prompt behind.
  }, [pathname]);

  const prompt = conflictPrompt(state);
  if (prompt === '' || pathname === '/sync') return null;
  return (
    <Link to="/sync" className="banner banner--warn banner--link" role="status">
      {prompt} ›
    </Link>
  );
}
