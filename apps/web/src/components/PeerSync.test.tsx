import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import type { PeerConflict, PeerSyncState } from '../api/peer.ts';
import { PeerConflictPrompt, PeerSync } from './PeerSync.tsx';

/** One request the component made, as the server would see it. */
interface Call {
  method: string;
  path: string;
  body: unknown;
}

const UNPAIRED: PeerSyncState = {
  instance_id: 'me',
  name: 'laptop',
  paired: 0,
  peer_url: '',
  peer_name: '',
  syncing: 0,
  interval_seconds: 30,
  last_sync_at: '',
  last_status: '',
  last_error: '',
  last_result: null,
  callers: [],
  conflicts: [],
  pending_decisions: 0,
};

const PAIRED: PeerSyncState = {
  ...UNPAIRED,
  paired: 1,
  peer_url: 'http://pi.local:8881',
  peer_name: 'pi',
  last_sync_at: '2026-08-23T12:00:00.000+00:00',
  last_status: 'ok',
  last_result: {
    uploaded: 2,
    downloaded: 1,
    deleted_local: 0,
    deleted_remote: 0,
    unchanged: 5,
    conflicts: 0,
    failed: 0,
  },
};

const CONFLICT: PeerConflict = {
  path: 'journal/Idea.md',
  local_hash: 'a',
  remote_hash: 'b',
  remote_rev: 'b',
  base_hash: 'c',
  local_size: 10,
  remote_size: 12,
  local_missing: 0,
  remote_missing: 0,
  mergeable: 1,
  has_base: 1,
  detected_at: '2026-08-23T12:00:00.000+00:00',
  peer_id: 'pi-id',
  peer_name: 'pi',
  origin: 'outgoing',
};

/**
 * Stand in for the server: `routes` maps "METHOD /path" to a status and a
 * body, and every request is recorded. A successful action's answer becomes
 * what the status route says from then on. An unlisted route is a 404, which is
 * also what a server without peer sync answers.
 */
function serve(routes: Record<string, { status?: number; body: unknown }>): Call[] {
  const calls: Call[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = new URL(String(input), 'http://localhost');
      const method = init?.method ?? 'GET';
      calls.push({
        method,
        path: url.pathname + url.search,
        body: typeof init?.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined,
      });
      const route = routes[`${method} ${url.pathname}`];
      // An action answers with the state it left behind, and that is what the
      // next poll reads too — as on a real server.
      if (route && !route.status && method !== 'GET') {
        routes['GET /api/peer/sync'] = { body: route.body };
      }
      const status = route?.status ?? (route ? 200 : 404);
      const body = route ? route.body : { error: 'no such endpoint' };
      return new Response(JSON.stringify(body), { status });
    }),
  );
  return calls;
}

function renderCard() {
  return render(
    <MemoryRouter>
      <PeerSync />
    </MemoryRouter>,
  );
}

beforeEach(() => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('PeerSync', () => {
  it('renders nothing on a server that cannot sync with another', async () => {
    const calls = serve({});
    const { container } = renderCard();
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(container).toBeEmptyDOMElement();
  });

  it('pairs by address and says what the first sync did', async () => {
    const user = userEvent.setup();
    const calls = serve({
      'GET /api/peer/sync': { body: UNPAIRED },
      'PUT /api/peer/sync/peer': { body: PAIRED },
    });
    renderCard();

    const field = await screen.findByLabelText(/other Thought Mesh’s address/);
    const submit = screen.getByRole('button', { name: 'Sync with it' });
    // Nothing to pair with yet.
    expect(submit).toBeDisabled();

    await user.type(field, '  pi.local  ');
    await user.click(submit);

    expect(await screen.findByText(/Now syncing with pi\./)).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'PUT')).toEqual({
      method: 'PUT',
      path: '/api/peer/sync/peer',
      body: { address: 'pi.local' },
    });
    // Paired: the status and the two actions replace the form.
    expect(screen.getByText('http://pi.local:8881')).toBeInTheDocument();
    expect(screen.getByText(/Last synced .+ — 2 up, 1 down\./)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sync now' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Stop syncing' })).toBeEnabled();
    expect(screen.queryByLabelText(/other Thought Mesh’s address/)).toBeNull();
  });

  it('reports an address nothing answers at, and stays unpaired', async () => {
    const user = userEvent.setup();
    serve({
      'GET /api/peer/sync': { body: UNPAIRED },
      'PUT /api/peer/sync/peer': {
        status: 502,
        body: { error: 'Pairing: could not reach the Thought Mesh at http://nope:8881' },
      },
    });
    renderCard();

    await user.type(await screen.findByLabelText(/other Thought Mesh’s address/), 'nope');
    await user.click(screen.getByRole('button', { name: 'Sync with it' }));

    expect(await screen.findByText(/could not reach the Thought Mesh/)).toBeInTheDocument();
    expect(screen.getByLabelText(/other Thought Mesh’s address/)).toHaveValue('nope');
  });

  it('shows why the other one cannot be reached, without hiding the controls', async () => {
    serve({
      'GET /api/peer/sync': {
        body: { ...PAIRED, last_status: 'error', last_error: 'pi: could not reach it' },
      },
    });
    renderCard();

    expect(await screen.findByText(/Can’t sync right now: pi: could not reach it\./)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sync now' })).toBeEnabled();
  });

  it('syncs now and stops, asking first', async () => {
    const user = userEvent.setup();
    const calls = serve({
      'GET /api/peer/sync': { body: PAIRED },
      'POST /api/peer/sync/run': { body: PAIRED },
      'DELETE /api/peer/sync/peer': { body: UNPAIRED },
    });
    renderCard();

    await user.click(await screen.findByRole('button', { name: 'Sync now' }));
    await waitFor(() => expect(calls.some((c) => c.path === '/api/peer/sync/run')).toBe(true));

    await user.click(screen.getByRole('button', { name: 'Stop syncing' }));
    expect(window.confirm).toHaveBeenCalledWith(expect.stringContaining('Stop syncing with pi?'));
    expect(await screen.findByText(/Stopped syncing/)).toBeInTheDocument();
    expect(screen.getByLabelText(/other Thought Mesh’s address/)).toBeInTheDocument();
  });

  it('lists a conflict and offers the three ways out', async () => {
    const user = userEvent.setup();
    const calls = serve({
      'GET /api/peer/sync': { body: { ...PAIRED, conflicts: [CONFLICT] } },
      'GET /api/peer/sync/conflicts/journal/Idea.md': {
        body: {
          ...CONFLICT,
          local: 'mine\n',
          remote: 'theirs\n',
          base: 'start\n',
          merged: 'merged\n',
          merge_conflicts: 0,
        },
      },
      'POST /api/peer/sync/resolve': { body: PAIRED },
    });
    renderCard();

    expect(await screen.findByText('1 note needs a decision')).toBeInTheDocument();
    expect(screen.getByText('changed on both sides')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Compare journal/Idea.md' }));

    // Both versions, each under the name of where it is.
    const panel = (await screen.findByText('On pi')).closest('.cloud__resolver') as HTMLElement;
    expect(within(panel).getByText('mine')).toBeInTheDocument();
    expect(within(panel).getByText('theirs')).toBeInTheDocument();
    expect(calls.at(-1)?.path).toBe('/api/peer/sync/conflicts/journal/Idea.md?peer_id=pi-id');

    // The three ways out are all there.
    expect(within(panel).getByRole('button', { name: 'Keep mine' })).toBeEnabled();
    expect(within(panel).getByRole('button', { name: 'Use pi’s' })).toBeEnabled();
    await user.click(within(panel).getByRole('button', { name: 'Merge them' }));

    const box = within(panel).getByRole('textbox');
    expect(box).toHaveValue('merged\n');
    await user.clear(box);
    await user.type(box, 'by hand');
    await user.click(within(panel).getByRole('button', { name: 'Save merged version' }));

    expect(await screen.findByText(/journal\/Idea\.md settled — the merged version wins on both\./)).toBeInTheDocument();
    expect(calls.find((c) => c.path === '/api/peer/sync/resolve')?.body).toEqual({
      path: 'journal/Idea.md',
      peer_id: 'pi-id',
      resolution: 'merge',
      content: 'by hand',
    });
    expect(screen.queryByText('1 note needs a decision')).toBeNull();
  });

  // The other server being off must not take the decision away: keeping one
  // version needs nothing read from over there.
  it('still offers to keep one version when the other cannot be read', async () => {
    const user = userEvent.setup();
    const calls = serve({
      'GET /api/peer/sync': { body: { ...PAIRED, conflicts: [CONFLICT] } },
      'GET /api/peer/sync/conflicts/journal/Idea.md': {
        status: 502,
        body: { error: 'pi: could not reach the Thought Mesh at http://pi.local:8881' },
      },
      'POST /api/peer/sync/resolve': { body: PAIRED },
    });
    renderCard();

    await user.click(await screen.findByRole('button', { name: 'Compare journal/Idea.md' }));
    expect(await screen.findByText(/can’t be read right now/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Merge them' })).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Keep mine' }));
    await waitFor(() =>
      expect(calls.find((c) => c.path === '/api/peer/sync/resolve')?.body).toMatchObject({
        resolution: 'keep_local',
      }),
    );
  });

  it('words a deletion as what it is, on the side that is called', async () => {
    const user = userEvent.setup();
    const incoming: PeerConflict = {
      ...CONFLICT,
      origin: 'incoming',
      peer_name: 'laptop',
      peer_id: 'laptop-id',
      remote_missing: 1,
      mergeable: 0,
    };
    serve({
      'GET /api/peer/sync': {
        body: {
          ...UNPAIRED,
          name: 'pi',
          conflicts: [incoming],
          callers: [
            { id: 'laptop-id', name: 'laptop', last_seen_at: '2026-08-23T12:00:00.000+00:00', conflicts: 1 },
          ],
        },
      },
      'GET /api/peer/sync/conflicts/journal/Idea.md': {
        body: { ...incoming, local: '', remote: '', base: '', merged: '', merge_conflicts: 0 },
      },
      'POST /api/peer/sync/resolve': {
        body: { ...UNPAIRED, pending_decisions: 1, callers: [] },
      },
    });
    renderCard();

    expect(await screen.findByText('edited here, deleted on laptop')).toBeInTheDocument();
    // The called side shows who calls it rather than a peer of its own.
    expect(screen.getByText(/syncs with this one/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Compare journal/Idea.md' }));
    await user.click(await screen.findByRole('button', { name: 'Delete it here too' }));

    // Nothing here can reach the caller: the answer waits for it.
    expect(await screen.findByText(/laptop picks that up the next time it calls\./)).toBeInTheDocument();
    expect(screen.getByText(/One decision made here is\s+waiting/)).toBeInTheDocument();
  });
});

describe('PeerConflictPrompt', () => {
  function renderAt(path: string) {
    return render(
      <MemoryRouter initialEntries={[path]}>
        <PeerConflictPrompt />
      </MemoryRouter>,
    );
  }

  it('prompts on other pages while a conflict waits, and leads to the Sync page', async () => {
    serve({ 'GET /api/peer/sync': { body: { ...PAIRED, conflicts: [CONFLICT] } } });
    renderAt('/');

    const prompt = await screen.findByRole('status');
    expect(prompt).toHaveTextContent(
      'A note was changed here and on pi while they were apart. Choose which to keep',
    );
    expect(prompt).toHaveAttribute('href', '/sync');
  });

  it('says nothing when nothing is waiting', async () => {
    const calls = serve({ 'GET /api/peer/sync': { body: PAIRED } });
    const { container } = renderAt('/');
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(container).toBeEmptyDOMElement();
  });

  it('stays out of the way on the Sync page, where the question is already asked', async () => {
    const calls = serve({ 'GET /api/peer/sync': { body: { ...PAIRED, conflicts: [CONFLICT] } } });
    const { container } = renderAt('/sync');
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(container).toBeEmptyDOMElement();
  });

  it('says nothing on a server that cannot sync with another', async () => {
    const calls = serve({});
    const { container } = renderAt('/');
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(container).toBeEmptyDOMElement();
  });
});
