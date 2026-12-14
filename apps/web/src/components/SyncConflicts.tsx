import { useEffect, useState } from 'react';
import type { CloudConflict, CloudConflictDetail, CloudResolution } from '../api/cloud.ts';

/**
 * The conflict list and its resolver, shared by the two syncs.
 *
 * A note that changed on both sides is the same question whether the other
 * side is a folder in Dropbox or another Thought Mesh, and it has the same
 * three answers: keep mine, take theirs, merge. Only the words for the other
 * side differ, and where its version is read from — which is what a
 * `ConflictSource` supplies.
 */
export interface ConflictSource<C extends CloudConflict = CloudConflict> {
  /** Tells one conflict from another; a path is not enough when two other
   * sides can contest the same note. */
  keyOf: (conflict: C) => string;
  /** Where the other version is, mid-sentence: "in the cloud", "on pi". */
  there: (conflict: C) => string;
  /** Whose the other version is, as a button says it: "the cloud’s", "pi’s". */
  theirs: (conflict: C) => string;
  /** Both versions and a merge of them, fetched when a conflict is opened. */
  load: (conflict: C) => Promise<CloudConflictDetail>;
}

/** What kind of collision this is, in the fewest words that stay honest. */
export function describeConflict(conflict: CloudConflict, there: string): string {
  if (conflict.local_missing === 1) return `deleted here, edited ${there}`;
  if (conflict.remote_missing === 1) return `edited here, deleted ${there}`;
  if (conflict.mergeable === 0) return 'changed on both sides — not text, so it can’t be merged';
  return 'changed on both sides';
}

function capitalize(text: string): string {
  return text === '' ? text : text[0]!.toUpperCase() + text.slice(1);
}

/**
 * The notes both sides changed, waiting on a decision.
 *
 * Listed rather than modal: a conflict is not urgent enough to block the page,
 * and several at once is ordinary after a week away from one device. Opening
 * one loads both versions — that costs a download, so it happens on demand.
 */
export function ConflictSection<C extends CloudConflict>({
  conflicts,
  source,
  intro,
  openKey,
  busy,
  onOpen,
  onResolve,
  onError,
}: {
  conflicts: C[];
  source: ConflictSource<C>;
  /** The paragraph under the heading: what these are and why they wait. */
  intro: React.ReactNode;
  openKey: string | null;
  busy: boolean;
  onOpen: (key: string | null) => void;
  onResolve: (conflict: C, resolution: CloudResolution, content?: string) => void;
  onError: (message: string) => void;
}) {
  return (
    <section className="cloud__conflicts" aria-label="Sync conflicts">
      <h2 className="section-title">
        {conflicts.length} {conflicts.length === 1 ? 'note needs' : 'notes need'} a decision
      </h2>
      <p className="muted">{intro}</p>
      <ul className="cloud__conflict-list">
        {conflicts.map((conflict) => {
          const key = source.keyOf(conflict);
          return (
            <li key={key} className="cloud__conflict">
              <div className="cloud__conflict-row">
                <div className="cloud__conflict-meta">
                  <span className="cloud__conflict-path">{conflict.path}</span>
                  <span className="muted">
                    {describeConflict(conflict, source.there(conflict))}
                  </span>
                </div>
                <button
                  type="button"
                  className="btn btn--small"
                  disabled={busy}
                  aria-expanded={openKey === key}
                  aria-label={`${openKey === key ? 'Close' : 'Compare'} ${conflict.path}`}
                  onClick={() => onOpen(openKey === key ? null : key)}
                >
                  {openKey === key ? 'Close' : 'Compare'}
                </button>
              </div>
              {openKey === key && (
                <ConflictResolver
                  conflict={conflict}
                  source={source}
                  busy={busy}
                  onResolve={onResolve}
                  onError={onError}
                />
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/**
 * One conflict, open: both versions side by side and the three ways out.
 *
 * The merge is computed by the server the moment this opens, and lands in an
 * editable box rather than being applied. Anything the merge could settle on
 * its own already is; what's left is marked, and the person who wrote both
 * halves is the only one who can say which stays.
 *
 * If the other version can't be read right now — the other side is switched
 * off — the two keep-one answers are still offered: they need no reading.
 */
function ConflictResolver<C extends CloudConflict>({
  conflict,
  source,
  busy,
  onResolve,
  onError,
}: {
  conflict: C;
  source: ConflictSource<C>;
  busy: boolean;
  onResolve: (conflict: C, resolution: CloudResolution, content?: string) => void;
  onError: (message: string) => void;
}) {
  const [detail, setDetail] = useState<CloudConflictDetail | null>(null);
  const [unreadable, setUnreadable] = useState(false);
  const [merged, setMerged] = useState('');
  const [showMerge, setShowMerge] = useState(false);
  const key = source.keyOf(conflict);

  useEffect(() => {
    let cancelled = false;
    source.load(conflict).then(
      (next) => {
        if (cancelled) return;
        setDetail(next);
        setMerged(next.merged);
      },
      (err: unknown) => {
        if (cancelled) return;
        setUnreadable(true);
        onError(err instanceof Error ? err.message : String(err));
      },
    );
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);

  const canMerge = conflict.mergeable === 1 && detail !== null && detail.mergeable === 1;
  const there = source.there(conflict);

  if (detail === null && !unreadable) {
    return (
      <div className="cloud__panel cloud__resolver">
        <p className="muted">Loading both versions…</p>
      </div>
    );
  }

  return (
    <div className="cloud__panel cloud__resolver">
      {unreadable && (
        <p className="muted">
          The version {there} can’t be read right now, so the two can’t be
          shown side by side or merged. You can still keep one of them.
        </p>
      )}
      {canMerge && detail && (
        <div className="cloud__versions">
          <ConflictVersion title="Here (this server)" text={detail.local} />
          <ConflictVersion title={capitalize(there)} text={detail.remote} />
        </div>
      )}

      {canMerge && detail && showMerge && (
        <label className="field">
          <span className="field__label">
            Merged{' '}
            {detail.merge_conflicts > 0 ? (
              <span className="muted">
                — {detail.merge_conflicts}{' '}
                {detail.merge_conflicts === 1 ? 'region' : 'regions'} both sides rewrote,
                marked below. Delete the half you don’t want.
              </span>
            ) : (
              <span className="muted">— nothing collided; this is ready to save.</span>
            )}
          </span>
          <textarea
            className="field__input cloud__merge-text"
            value={merged}
            onChange={(e) => setMerged(e.target.value)}
            rows={12}
            spellCheck={false}
          />
          {detail.has_base === 0 && (
            <span className="muted">
              The version these two grew apart from isn’t available, so the
              merge could only keep what they still have in common.
            </span>
          )}
        </label>
      )}

      <div className="form__actions cloud__resolutions">
        <button
          type="button"
          className="btn"
          disabled={busy}
          onClick={() => onResolve(conflict, 'keep_local')}
        >
          {conflict.local_missing === 1 ? 'Keep it deleted' : 'Keep mine'}
        </button>
        <button
          type="button"
          className="btn"
          disabled={busy}
          onClick={() => onResolve(conflict, 'keep_remote')}
        >
          {conflict.remote_missing === 1
            ? 'Delete it here too'
            : `Use ${source.theirs(conflict)}`}
        </button>
        {canMerge &&
          (showMerge ? (
            <button
              type="button"
              className="btn btn--primary"
              disabled={busy}
              onClick={() => onResolve(conflict, 'merge', merged)}
            >
              {busy ? 'Saving…' : 'Save merged version'}
            </button>
          ) : (
            <button
              type="button"
              className="btn btn--primary"
              disabled={busy}
              onClick={() => setShowMerge(true)}
            >
              Merge them
            </button>
          ))}
      </div>
      <p className="muted">
        Whichever you pick, both sides end up holding it — the note stops
        being a conflict rather than becoming one again next run.
      </p>
    </div>
  );
}

/** One version of a contested note, shown read-only for comparison. */
function ConflictVersion({ title, text }: { title: string; text: string }) {
  return (
    <div className="cloud__version">
      <h3 className="cloud__version-title">{title}</h3>
      <pre className="cloud__version-text">{text === '' ? '(empty)' : text}</pre>
    </div>
  );
}
