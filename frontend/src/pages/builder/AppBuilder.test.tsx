import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ChangeDetail, ChangeSummary } from '../../api/builder';
import { AppBuilderPage } from './AppBuilderPage';

const SUMMARY: ChangeSummary = {
  id: 'c1',
  number: 'CR-000001',
  title: 'Ask for the temperature when receiving',
  status: 'DRAFTING',
  working: false,
  requestedBy: 'BOSS',
  createdAt: '2026-11-23T10:00:00Z',
  updatedAt: '2026-11-23T10:05:00Z',
  planning: false,
  area: 'Receiving',
};

function detail(working: boolean, extra: Partial<ChangeDetail> = {}): ChangeDetail {
  return {
    change: { ...SUMMARY, working },
    entries: [
      { seq: 1, role: 'PERSON', blocks: [{ type: 'text', text: 'Ask for the temperature when receiving chilled items' }], model: null, at: '' },
      {
        seq: 2,
        role: 'AGENT',
        blocks: [
          { type: 'text', text: 'Let me look at receiving.' },
          { type: 'tool_call', id: 't1', name: 'read_file', input: { path: 'frontend/src/pages/rf/Receiving.tsx' } },
          { type: 'tool_call', id: 't2', name: 'write_file', input: { path: '.github/x.yml', content: 'x' } },
        ],
        model: 'claude-opus-5-5',
        at: '',
      },
      {
        seq: 3,
        role: 'RESULTS',
        blocks: [
          { type: 'tool_result', callId: 't1', content: '1\timport', error: false },
          { type: 'tool_result', callId: 't2', content: "can't be changed by the App Builder", error: true },
        ],
        model: null,
        at: '',
      },
      { seq: 4, role: 'AGENT', blocks: [{ type: 'text', text: 'Should this apply to every owner?' }], model: 'claude-opus-5-5', at: '' },
    ],
    files: ['M frontend/src/pages/rf/Receiving.tsx'],
    branch: 'change/cr-000001',
    lastProblem: null,
    inputTokens: 1200,
    outputTokens: 80,
    accepted: null,
    preview: null,
    questions: null,
    discarded: null,
    developer: true,
    testData: null,
    regression: null,
    plan: { latest: 'p0', approvedId: 'p0', approvedBy: 'BOSS', approvedAt: '2026-11-23T10:02:00Z' },
    summary: null,
    ...extra,
  };
}

const ACCEPTED = { at: '2026-11-23T11:00:00Z', by: 'BOSS', into: 'builder', upToDate: true };

const WRITTEN = {
  overview: 'Receivers now record the temperature of chilled items as they receive them.',
  built: [{ area: 'Handheld Receiving', what: 'Receiving asks for the temperature of chilled items.' }],
  implement: ['Give receivers the new temperature field training.'],
  test: [{ scenario: 'Receive a chilled item on a handheld', steps: ['Start receiving an ASN with a chilled item'], expect: 'The handheld asks for the temperature.' }],
  notes: ["It doesn't apply to frozen items."],
};

let sent: { method: string; path: string; body: Record<string, unknown> | null }[];
let current: ChangeDetail;
let seen: string[];
/** More change requests in the list, besides the open one. */
let others: ChangeSummary[];

function show(path: string) {
  render(
    <MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <Routes>
        <Route path="/builder" element={<AppBuilderPage />} />
        <Route path="/builder/:id" element={<AppBuilderPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  sent = [];
  seen = [];
  others = [];
  current = detail(false);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string, init: RequestInit = {}) => {
      const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
      const method = init.method ?? 'GET';
      if (path === '/api/builder/status') return json({ enabled: true, model: 'm', checks: true, previews: true, acceptBranch: 'builder' });
      if (path.endsWith('/seen')) {
        seen.push(path);
        return new Response(null, { status: 204 });
      }
      if (method === 'GET') return json(path === '/api/builder/changes' ? [{ ...SUMMARY, working: current.change.working, status: current.change.status }, ...others] : current);
      sent.push({ method, path, body: init.body ? JSON.parse(String(init.body)) : null });
      if (path.endsWith('/messages')) {
        current = detail(true);
        return json(current, 202);
      }
      if (path.endsWith('/stop')) return json(current);
      if (path.endsWith('/preview') && method === 'POST') {
        current = detail(false, { preview: { state: 'STARTING', url: 'http://127.0.0.1:8090', upToDate: true, step: 'Building the screens', problem: null, since: '', signIn: null, data: 'COPY', copiedAt: null } });
        return json(current, 202);
      }
      if (path.endsWith('/preview') && method === 'DELETE') {
        current = detail(false);
        return json(current);
      }
      if (path.endsWith('/answers')) {
        current = detail(true);
        return json(current, 202);
      }
      if (path.endsWith('/discard')) {
        current = detail(false, { change: { ...SUMMARY, status: 'DISCARDED' }, discarded: { at: '2026-11-23T12:00:00Z', by: 'BOSS', reason: 'Not needed' } });
        return json(current);
      }
      if (path.endsWith('/reopen')) {
        current = detail(false);
        return json(current);
      }
      if (path.endsWith('/regression')) {
        current = detail(false, {
          regression: { state: 'RUNNING', upToDate: true, startedBy: 'BOSS', startedAt: '2026-11-23T11:00:00Z', finishedAt: null, server: null, screens: null },
        });
        return json(current, 202);
      }
      if (path.endsWith('/plan/approve')) {
        current = detail(true, { change: { ...SUMMARY, working: true, planning: false } });
        return json(current, 202);
      }
      if (path.endsWith('/summary')) {
        // It is written in the background: the page polls until it is there.
        const accepted = { change: { ...SUMMARY, status: 'ACCEPTED' as const }, accepted: ACCEPTED };
        current = detail(false, { ...accepted, summary: { state: 'READY', summary: WRITTEN, by: 'BOSS', at: '2026-11-23T12:00:00Z', problem: null } });
        return json(detail(false, { ...accepted, summary: { state: 'WRITING', summary: null, by: 'BOSS', at: null, problem: null } }), 202);
      }
      if (path.endsWith('/accept')) {
        current = detail(false, { change: { ...SUMMARY, status: 'ACCEPTED' }, accepted: { at: '2026-11-23T11:00:00Z', by: 'BOSS', into: 'builder', upToDate: true } });
        return json(current);
      }
      return json(detail(true), 201);
    }),
  );
});

afterEach(() => {
  window.localStorage.clear();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

/** A change request being planned: the agent proposed a plan, was asked for more, and proposed it again. */
function planning(): ChangeDetail {
  const plan = (summary: string) => ({
    summary,
    requirements: [{ requirement: 'Receiving asks for the temperature of chilled items', detail: 'Between -30 and 30 °C' }],
    changes: [{ area: 'Handheld Receiving', what: 'A temperature step.' }],
    acceptance: ['Receive a chilled item and give its temperature'],
    out_of_scope: ['Frozen items'],
    technical_notes: 'A new column on receipts.',
  });
  return detail(false, {
    change: { ...SUMMARY, planning: true },
    files: [],
    plan: { latest: 'p2', approvedId: null, approvedBy: null, approvedAt: null },
    entries: [
      { seq: 1, role: 'PERSON', blocks: [{ type: 'text', text: 'Ask for the temperature when receiving' }], model: null, at: '' },
      { seq: 2, role: 'AGENT', blocks: [{ type: 'tool_call', id: 'p1', name: 'propose_plan', input: plan('Temperatures on receipt.') }], model: null, at: '' },
      { seq: 3, role: 'RESULTS', blocks: [{ type: 'tool_result', callId: 'p1', content: 'The plan is shown to them to approve.', error: false }], model: null, at: '' },
      { seq: 4, role: 'PERSON', blocks: [{ type: 'text', text: 'Only for chilled items' }], model: null, at: '' },
      { seq: 5, role: 'AGENT', blocks: [{ type: 'tool_call', id: 'p2', name: 'propose_plan', input: plan('Temperatures for chilled items.') }], model: null, at: '' },
      { seq: 6, role: 'RESULTS', blocks: [{ type: 'tool_result', callId: 'p2', content: 'The plan is shown to them to approve.', error: false }], model: null, at: '' },
    ],
  });
}

describe('App Builder', () => {
  it('lists open change requests by the functional area they are about, in the order a warehouse works', async () => {
    others = [
      { ...SUMMARY, id: 'c2', number: 'CR-000002', title: 'Show the carrier on the pick list', area: 'Picking' },
      { ...SUMMARY, id: 'c3', number: 'CR-000003', title: 'Print a label for each pallet received', area: 'Receiving' },
      { ...SUMMARY, id: 'c4', number: 'CR-000004', title: 'Old idea', area: 'Shipping', status: 'DISCARDED' },
    ];
    show('/builder');

    const receiving = await screen.findByRole('region', { name: 'Receiving' });
    expect(within(receiving).getByRole('heading')).toHaveTextContent('Receiving 2');
    expect(within(receiving).getAllByRole('link').map((l) => l.textContent)).toEqual([
      expect.stringContaining('Ask for the temperature'),
      expect.stringContaining('Print a label'),
    ]);
    const picking = screen.getByRole('region', { name: 'Picking' });
    expect(within(picking).getByRole('link')).toHaveTextContent('Show the carrier on the pick list');
    // Areas follow the warehouse's flow, and areas with nothing in them aren't shown.
    expect(screen.getAllByRole('region').map((r) => r.getAttribute('aria-label'))).toEqual(['Receiving', 'Picking']);
    // Closed ones stay together at the end.
    expect(within(screen.getByRole('list', { name: 'Closed change requests' })).getByRole('link')).toHaveTextContent('Old idea');
  });

  it('sends screenshots with what you say, chosen or pasted', async () => {
    const user = userEvent.setup({ applyAccept: false });
    show('/builder/c1');
    const box = await screen.findByLabelText('Reply to the agent');
    await user.upload(screen.getByLabelText('Pictures to add'), new File(['PNGDATA'], 'receiving.png', { type: 'image/png' }));
    const waiting = await screen.findByRole('list', { name: 'Pictures to send' });
    expect(within(waiting).getByRole('img', { name: 'receiving.png' })).toBeInTheDocument();

    // Something that isn't a picture is refused.
    await user.upload(screen.getByLabelText('Pictures to add'), new File(['x'], 'notes.txt', { type: 'text/plain' }));
    expect(await screen.findByText(/notes.txt isn't a picture/)).toBeInTheDocument();

    fireEvent.paste(box, { clipboardData: { files: [new File(['GIFDATA'], 'pasted.gif', { type: 'image/gif' })] } });
    expect(await within(waiting).findByRole('img', { name: 'pasted.gif' })).toBeInTheDocument();
    await user.click(within(waiting).getByRole('button', { name: 'Remove pasted.gif' }));
    expect(within(waiting).queryByRole('img', { name: 'pasted.gif' })).not.toBeInTheDocument();

    await user.type(box, 'This screen needs a temperature');
    await user.click(screen.getByRole('button', { name: 'Send' }));
    expect(sent).toEqual([
      {
        method: 'POST',
        path: '/api/builder/changes/c1/messages',
        body: { text: 'This screen needs a temperature', images: [{ name: 'receiving.png', mediaType: 'image/png', data: btoa('PNGDATA') }] },
      },
    ]);
    await waitFor(() => expect(screen.queryByRole('list', { name: 'Pictures to send' })).not.toBeInTheDocument());
  });

  it('shows the pictures people added in the conversation', async () => {
    const base = detail(false);
    current = {
      ...base,
      entries: [
        {
          seq: 1,
          role: 'PERSON',
          blocks: [{ type: 'text', text: 'Like this' }, { type: 'image', id: 'i1', mediaType: 'image/png', name: 'receiving.png' }],
          model: null,
          at: '',
        },
        ...base.entries.slice(1),
      ],
    };
    show('/builder/c1');
    const picture = await screen.findByRole('img', { name: 'receiving.png' });
    expect(picture).toHaveAttribute('src', '/api/builder/changes/c1/images/i1');
    expect(picture.closest('a')).toHaveAttribute('href', '/api/builder/changes/c1/images/i1');
  });

  it("shows the agent's plan to read, and builds only once it is approved", async () => {
    const user = userEvent.setup();
    current = planning();
    show('/builder/c1');
    expect(await screen.findByRole('group', { name: 'Plan for your approval' })).toHaveTextContent('Temperatures for chilled items.');
    expect(screen.getByRole('group', { name: 'Earlier plan, replaced by a newer one' })).toBeInTheDocument();
    expect(screen.getByText('Planning', { selector: '.stage' })).toBeInTheDocument();
    expect(screen.getByText(/The plan is ready/)).toBeInTheDocument();
    expect(screen.getByLabelText('Reply to the agent')).toHaveAttribute('placeholder', 'Ask about the plan, or say what to change or add');
    // Nothing is built yet, so there is nothing to preview or accept.
    expect(screen.queryByRole('button', { name: 'Accept' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Preview' })).not.toBeInTheDocument();

    const card = screen.getByRole('group', { name: 'Plan for your approval' });
    await user.click(within(card).getByRole('button', { name: 'Open plan' }));
    const page = screen.getByRole('dialog');
    expect(page).toHaveTextContent('Functional requirements');
    expect(page).toHaveTextContent('FR-1Receiving asks for the temperature of chilled items');
    expect(page).toHaveTextContent('Frozen items');
    // How it is built is for developer mode.
    expect(page).not.toHaveTextContent('Technical notes');
    await user.click(within(page).getByRole('button', { name: 'Approve plan and build' }));
    expect(sent).toEqual([{ method: 'POST', path: '/api/builder/changes/c1/plan/approve', body: { callId: 'p2' } }]);
    expect(await screen.findByText('Building', { selector: '.stage' })).toBeInTheDocument();
  });

  it("can't approve a plan while the agent has questions waiting", async () => {
    current = {
      ...planning(),
      questions: { callId: 'q1', intro: null, questions: [{ question: 'Which owners?', options: [], multiple: false, recommended: null }] },
    };
    show('/builder/c1');
    const card = await screen.findByRole('group', { name: 'Plan for your approval' });
    expect(within(card).queryByRole('button', { name: 'Approve plan and build' })).not.toBeInTheDocument();
  });

  it("starts a change request from a requirements document alone, and refuses what the agent can't read", async () => {
    const user = userEvent.setup({ applyAccept: false });
    show('/builder');
    await screen.findByLabelText('Describe the change');
    const send = screen.getByRole('button', { name: 'Send' });
    expect(send).toBeDisabled();

    await user.upload(screen.getByLabelText('Documents to attach'), new File(['old'], 'Spec.doc', { type: 'application/msword' }));
    expect(await screen.findByText(/Spec.doc is an old Word document/)).toBeInTheDocument();
    await user.upload(screen.getByLabelText('Documents to attach'), new File(['x'], 'sheet.xlsx'));
    expect(await screen.findByText(/sheet.xlsx isn't a document the agent can read/)).toBeInTheDocument();

    await user.upload(screen.getByLabelText('Documents to attach'), new File(['%PDF-1.4 spec'], 'Chilled spec.pdf', { type: 'application/pdf' }));
    const waiting = await screen.findByRole('list', { name: 'Documents to send' });
    expect(within(waiting).getByText('Chilled spec.pdf')).toBeInTheDocument();
    expect(within(waiting).getByText('13 bytes')).toBeInTheDocument();
    expect(send).toBeEnabled();

    await user.click(send);
    expect(sent[0]).toEqual({
      method: 'POST',
      path: '/api/builder/changes',
      body: { text: '', documents: [{ name: 'Chilled spec.pdf', data: btoa('%PDF-1.4 spec') }] },
    });
  });

  it('shows the documents people attached, to download', async () => {
    const base = detail(false);
    current = {
      ...base,
      entries: [
        {
          seq: 1,
          role: 'PERSON',
          blocks: [
            { type: 'document', id: 'd1', pdf: true, name: 'Chilled spec.pdf', pages: 12 },
            { type: 'text', text: 'Build this' },
          ],
          model: null,
          at: '',
        },
        ...base.entries.slice(1),
      ],
    };
    show('/builder/c1');
    const attached = await screen.findByRole('list', { name: 'Attached documents' });
    const link = within(attached).getByRole('link', { name: /Chilled spec.pdf/ });
    expect(link).toHaveAttribute('href', '/api/builder/changes/c1/documents/d1');
    expect(within(link).getByText('12 pages')).toBeInTheDocument();
    expect(screen.getByText('Build this')).toBeInTheDocument();
  });

  it('starts a change request from what someone describes', async () => {
    const user = userEvent.setup();
    show('/builder');
    expect(await screen.findByRole('link', { name: /Ask for the temperature/ })).toBeInTheDocument();
    await user.type(screen.getByLabelText('Describe the change'), 'Add a carrier field to orders');
    await user.click(screen.getByRole('button', { name: 'Send' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes', body: { text: 'Add a carrier field to orders' } });
    expect(await screen.findByRole('heading', { name: 'Ask for the temperature when receiving' })).toBeInTheDocument();
  });

  it('shows the conversation in plain words, with what the agent did tucked away', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    let conversation = await screen.findByRole('list', { name: 'Conversation' });
    // Even a developer sees the business view first.
    expect(within(conversation).getByText('Looked through the WMS')).toBeInTheDocument();
    expect(within(conversation).getByText('Made changes')).toBeInTheDocument();
    expect(screen.queryByText(/Receiving\.tsx/)).not.toBeInTheDocument();
    expect(screen.queryByText('Developer details')).not.toBeInTheDocument();

    await user.click(screen.getByLabelText(/Developer mode/));
    conversation = screen.getByRole('list', { name: 'Conversation' });
    const turns = within(conversation).getAllByRole('listitem', { name: '' }).filter((li) => li.classList.contains('turn'));
    expect(turns).toHaveLength(3);
    expect(turns[0]).toHaveTextContent('Ask for the temperature when receiving chilled items');
    expect(turns[1]).toHaveTextContent('Let me look at receiving.');
    expect(within(turns[1]).getByText('2 steps: read, wrote')).toBeInTheDocument();
    expect(within(turns[1]).getByText('Wrote .github/x.yml').closest('li')).toHaveClass('step--refused');
    expect(turns[2]).toHaveTextContent('Should this apply to every owner?');
    const files = screen.getByRole('list', { name: 'Files changed' });
    expect(within(files).getByRole('listitem')).toHaveTextContent('ChangedReceiving.tsxfrontend/src/pages/rf');
    expect(screen.getByText('1: 1 changed')).toBeInTheDocument();
  });

  it('carries the conversation on, and waits while the agent works', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    await user.type(await screen.findByLabelText('Reply to the agent'), 'Only for chilled items');
    await user.click(screen.getByRole('button', { name: 'Send' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/messages', body: { text: 'Only for chilled items' } });
    expect(await screen.findByText('The agent is working on this…')).toBeInTheDocument();
    expect(screen.getByLabelText('Reply to the agent')).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Stop' }));
    expect(sent[1]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/stop', body: null });
  });

  it('says why the agent stopped', async () => {
    current = detail(false, { lastProblem: 'Claude is busy or the account’s limit is reached. Try again in a minute.' });
    show('/builder/c1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Claude is busy');
  });

  it('previews the change, and says how far it has got', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    await user.click(await screen.findByRole('button', { name: 'Preview' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/preview', body: null });
    expect(await screen.findByText(/Starting the preview: Building the screens/)).toBeInTheDocument();
    current = detail(false, {
      preview: {
        state: 'RUNNING',
        url: 'http://127.0.0.1:8090',
        upToDate: false,
        step: null,
        problem: null,
        since: '',
        signIn: { userCode: 'BOSS', password: 'abcd-efgh-jkmn-pqrs', note: null },
        data: 'DEMO',
        copiedAt: null,
      },
    });
    expect(await screen.findByRole('link', { name: /127\.0\.0\.1:8090/ }, { timeout: 4000 })).toHaveAttribute('href', 'http://127.0.0.1:8090');
    expect(screen.getByText(/restart it to see the latest/)).toBeInTheDocument();
    expect(screen.getByText(/Sign in as/)).toHaveTextContent('Sign in as BOSS with password');
    expect(screen.getByLabelText('Preview password')).not.toHaveTextContent('abcd');
    await user.click(screen.getByRole('button', { name: 'Show' }));
    expect(screen.getByLabelText('Preview password')).toHaveTextContent('abcd-efgh-jkmn-pqrs');
    await user.click(screen.getByRole('button', { name: 'Stop preview' }));
    expect(sent.at(-1)).toEqual({ method: 'DELETE', path: '/api/builder/changes/c1/preview', body: null });
    expect(await screen.findByRole('button', { name: 'Preview' })).toBeInTheDocument();
  });

  const RUNNING_COPY: ChangeDetail['preview'] = {
    state: 'RUNNING',
    url: 'http://127.0.0.1:8090',
    upToDate: true,
    step: null,
    problem: null,
    since: '',
    signIn: { userCode: null, password: null, note: "Sign in with your own WMS account: this preview has a copy of the WMS's users." },
    data: 'COPY',
    copiedAt: '2026-11-23T10:30:00Z',
  };

  it('runs the preview on a copy of the data, and restarts it fresh or keeping its data', async () => {
    const user = userEvent.setup();
    current = detail(false, { preview: RUNNING_COPY, testData: { state: 'IDLE', notes: [], plan: null } });
    show('/builder/c1');
    expect(await screen.findByText(/running on a copy of the WMS's data, taken at/)).toBeInTheDocument();
    expect(screen.getByText(/Sign in with your own WMS account/)).toBeInTheDocument();
    // Test data is made inside the preview, beside its screens; this page says where.
    expect(screen.getByText(/Need more data to try it\?/)).toHaveTextContent('use Make test data at the bottom right');
    expect(screen.queryByRole('region', { name: 'Make test data' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Restart keeping its data' }));
    expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/builder/changes/c1/preview?keepData=true', body: null });
  });

  it('accepts the change once it is confirmed', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    await user.click(await screen.findByRole('button', { name: 'Accept' }));
    expect(screen.getByRole('group', { name: 'Confirm accept' })).toHaveTextContent('puts this change into builder');
    expect(sent).toHaveLength(0);
    // You're asked whether to run the regression tests first; here, no.
    expect(screen.getByRole('group', { name: 'Confirm accept' })).toHaveTextContent('Run the regression tests first?');
    await user.click(screen.getByRole('button', { name: 'Accept without them' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/accept', body: null });
    expect(await screen.findByText(/Accepted into builder by BOSS/)).toHaveTextContent('This change request is done, so it can only be read');
    expect(document.querySelector('.builder__head .stage')).toHaveTextContent('Accepted');
    // Accepted is done: the conversation stays to read, but nothing more is said, tested, accepted or discarded.
    expect(screen.getByRole('list', { name: 'Conversation' })).toBeInTheDocument();
    expect(screen.queryByLabelText('Reply to the agent')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Accept' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Discard' })).not.toBeInTheDocument();
  });

  it('writes the final summary of an accepted change request when asked, in business terms', async () => {
    const user = userEvent.setup();
    current = detail(false, { change: { ...SUMMARY, status: 'ACCEPTED' }, accepted: ACCEPTED });
    show('/builder/c1');
    await user.click(await screen.findByRole('button', { name: 'Change request summary' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/summary', body: null });
    const page = screen.getByRole('dialog', { name: SUMMARY.title });
    expect(page).toHaveTextContent('CR-000001 · Change request summary');
    expect(await within(page).findByText(/Writing the summary/)).toBeInTheDocument();
    expect(await within(page).findByText(WRITTEN.overview, {}, { timeout: 4000 })).toBeInTheDocument();
    expect(within(page).getByRole('heading', { name: 'What was built' })).toBeInTheDocument();
    expect(within(page).getByText('Receiving asks for the temperature of chilled items.')).toBeInTheDocument();
    expect(within(page).getByRole('heading', { name: 'How to put it to use' })).toBeInTheDocument();
    expect(within(page).getByText('Give receivers the new temperature field training.')).toBeInTheDocument();
    expect(within(page).getByRole('heading', { name: 'How to test it' })).toBeInTheDocument();
    expect(within(page).getByText('Receive a chilled item on a handheld')).toBeInTheDocument();
    expect(within(page).getByText(/The handheld asks for the temperature/)).toBeInTheDocument();
    expect(within(page).getByText("It doesn't apply to frozen items.")).toBeInTheDocument();

    // Opened again, it is there: it isn't written again unless asked.
    await user.click(within(page).getAllByRole('button', { name: 'Close' })[0]);
    await user.click(screen.getByRole('button', { name: 'Change request summary' }));
    expect(sent).toHaveLength(1);
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Write it again' }));
    expect(sent[1]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/summary', body: null });
  });

  it('runs the regression tests in the background when asked at accept, and waits for them', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    await user.click(await screen.findByRole('button', { name: 'Accept' }));
    await user.click(screen.getByRole('button', { name: 'Run regression tests' }));
    expect(sent).toEqual([{ method: 'POST', path: '/api/builder/changes/c1/regression', body: null }]);
    const panel = await screen.findByRole('region', { name: 'Regression tests' });
    expect(panel).toHaveTextContent("you'll get an alert when they finish");
    // Nothing is accepted meanwhile.
    expect(screen.getByRole('button', { name: 'Accept' })).toBeDisabled();
  });

  const FAILED: ChangeDetail['regression'] = {
    state: 'FAILED',
    upToDate: true,
    startedBy: 'BOSS',
    startedAt: '2026-11-23T11:00:00Z',
    finishedAt: '2026-11-23T11:08:00Z',
    server: { passed: 371, failed: 1, failures: ['PickingTest.aShortPickIsReported'], output: 'expected 2 but was 3' },
    screens: { passed: 287, failed: 0, failures: [], output: null },
  };

  it('says what the regression tests broke, and can ask the agent to fix it', async () => {
    const user = userEvent.setup();
    current = detail(false, { regression: FAILED });
    show('/builder/c1');
    const panel = await screen.findByRole('region', { name: 'Regression tests' });
    expect(panel).toHaveTextContent('found something broken');
    expect(within(panel).getByText('PickingTest.aShortPickIsReported')).toBeInTheDocument();
    expect(panel).toHaveTextContent('Screens: 287 checks passed');
    await user.click(within(panel).getByRole('button', { name: 'Ask the agent to fix it' }));
    const asked = sent.at(-1)!;
    expect(asked.path).toBe('/api/builder/changes/c1/messages');
    expect(String(asked.body!.text)).toContain('1 server test failed: PickingTest.aShortPickIsReported');
    expect(String(asked.body!.text)).toContain('expected 2 but was 3');
  });

  it("asks the agent to fix even a run where nearly everything broke, in a message short enough to send", async () => {
    const user = userEvent.setup();
    const failures = Array.from({ length: 343 }, (_, i) => `SomeTest.check${i}`);
    const output = Array.from({ length: 80 }, (_, i) => `[ERROR] SomeTest.check${i} » IllegalState ${'context '.repeat(300)}`).join('\n');
    current = detail(false, {
      regression: { ...FAILED, server: { passed: 42, failed: 343, failures, output } },
    });
    show('/builder/c1');
    const panel = await screen.findByRole('region', { name: 'Regression tests' });
    await user.click(within(panel).getByRole('button', { name: 'Ask the agent to fix it' }));
    const text = String(sent.at(-1)!.body!.text);
    expect(text.length).toBeLessThan(20_000);
    expect(text).toContain('343 server tests failed: SomeTest.check0;');
    expect(text).toContain('and 318 more');
    expect(text).toContain('SomeTest.check79 » IllegalState');
  });

  it('shows people who aren\'t developers where it broke, and lets them accept anyway', async () => {
    const user = userEvent.setup();
    current = detail(false, {
      developer: false,
      regression: { ...FAILED, server: { passed: 371, failed: 1, failures: ['picking'], output: null } },
    });
    show('/builder/c1');
    const panel = await screen.findByRole('region', { name: 'Regression tests' });
    expect(panel).toHaveTextContent('1 failed in picking');
    expect(within(panel).queryByText('What the tests printed')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Accept' }));
    expect(screen.getByRole('group', { name: 'Confirm accept' })).toHaveTextContent('found something broken');
    expect(screen.getByRole('button', { name: 'Accept anyway' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Run regression tests' })).not.toBeInTheDocument();
  });

  it('accepts straight away once the regression tests passed, unless the change has changed since', async () => {
    const user = userEvent.setup();
    const passed = { ...FAILED!, state: 'PASSED' as const, server: { passed: 372, failed: 0, failures: [], output: null } };
    current = detail(false, { regression: passed });
    show('/builder/c1');
    expect(await screen.findByText(/The regression tests passed at/)).toHaveTextContent('server 372 checks and screens 287 checks');
    await user.click(screen.getByRole('button', { name: 'Accept' }));
    expect(screen.getByRole('group', { name: 'Confirm accept' })).toHaveTextContent('The regression tests passed on this change.');
    expect(screen.getByRole('button', { name: 'Accept change' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));

    current = detail(false, { regression: { ...passed, upToDate: false } });
    await user.click(screen.getByRole('button', { name: 'Run them again' }));
    expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/builder/changes/c1/regression', body: null });
  });

  it('has nothing to preview or accept before the agent changes anything', async () => {
    current = detail(false, { files: [] });
    show('/builder/c1');
    expect(await screen.findByRole('button', { name: 'Accept' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Preview' })).toBeDisabled();
  });

  const ASKING: Partial<ChangeDetail> = {
    files: [],
    questions: {
      callId: 'q1',
      intro: 'Two things decide how staging works.',
      questions: [
        {
          question: 'How should stock get into staging?',
          options: [
            { label: 'Inventory Move', description: null },
            { label: 'Put-away', description: 'As a stop on the way to storage' },
          ],
          multiple: true,
          recommended: 'Inventory Move',
        },
        { question: 'Should orders pick from staging?', options: [{ label: 'Yes', description: null }, { label: 'No', description: null }], multiple: false, recommended: 'No' },
        { question: 'Anything else?', options: [], multiple: false, recommended: null },
      ],
    },
  };

  it('opens the agent\'s questions as a form, with its recommendations picked', async () => {
    const user = userEvent.setup();
    current = detail(false, ASKING);
    show('/builder/c1');
    const form = await screen.findByRole('dialog', { name: 'The agent has a few questions' });
    expect(form).toHaveTextContent('Two things decide how staging works.');
    expect(within(form).getByRole('checkbox', { name: /Inventory Move/ })).toBeChecked();
    expect(within(form).getByRole('radio', { name: /No/ })).toBeChecked();
    const send = within(form).getByRole('button', { name: 'Send answers' });
    expect(send).toBeDisabled();

    await user.click(within(form).getByRole('checkbox', { name: /Put-away/ }));
    await user.click(within(form).getByRole('radio', { name: /Something else/ }));
    expect(within(form).getByRole('radio', { name: /No/ })).not.toBeChecked();
    await user.type(within(form).getByLabelText('Your answer to question 2'), 'Only when short');
    await user.type(within(form).getByLabelText('Anything else?'), 'Count them');
    await user.click(send);

    expect(sent[0]).toEqual({
      method: 'POST',
      path: '/api/builder/changes/c1/answers',
      body: {
        callId: 'q1',
        answers: [
          { question: 0, chosen: ['Inventory Move', 'Put-away'], other: null },
          { question: 1, chosen: [], other: 'Only when short' },
          { question: 2, chosen: [], other: 'Count them' },
        ],
      },
    });
    expect(await screen.findByText('The agent is working on this…')).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('can be put aside and opened again, or answered in the chat', async () => {
    const user = userEvent.setup();
    current = detail(false, ASKING);
    show('/builder/c1');
    const form = await screen.findByRole('dialog');
    await user.click(within(form).getByRole('button', { name: 'Answer in the chat instead' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(screen.getByText(/waiting for your answers/)).toBeInTheDocument();
    expect(screen.getByLabelText('Reply to the agent')).toHaveAttribute('placeholder', 'Or answer the questions in your own words');
    await user.click(screen.getByRole('button', { name: 'Answer' }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('closes a change request with a reason, and opens it again', async () => {
    const user = userEvent.setup();
    show('/builder/c1');
    await user.click(await screen.findByRole('button', { name: 'Discard' }));
    const confirm = screen.getByRole('group', { name: 'Confirm close' });
    await user.type(within(confirm).getByLabelText('Why it is being closed'), 'Not needed');
    await user.click(within(confirm).getByRole('button', { name: 'Close change request' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/discard', body: { reason: 'Not needed' } });

    expect(await screen.findByText(/Closed by BOSS on .*: Not needed/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Reply to the agent')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Accept' })).not.toBeInTheDocument();
    expect(await screen.findByRole('list', { name: 'Closed change requests' })).toHaveTextContent('Discarded');

    await user.click(screen.getByRole('button', { name: 'Reopen' }));
    expect(sent[1]).toEqual({ method: 'POST', path: '/api/builder/changes/c1/reopen', body: null });
    expect(await screen.findByLabelText('Reply to the agent')).toBeInTheDocument();
  });

  it('shows the agent\'s summary as a card that opens a summary page', async () => {
    const user = userEvent.setup();
    const base = detail(false);
    current = {
      ...base,
      entries: [
        ...base.entries,
        {
          seq: 5,
          role: 'AGENT',
          blocks: [
            { type: 'text', text: 'Done. **Staging** is ready:\n\n- one\n- two' },
            {
              type: 'tool_call',
              id: 'r1',
              name: 'report_change',
              input: {
                headline: 'Staging is a new location type, ready to try.',
                changes: [
                  { area: 'Locations page', what: 'Staging is in the type list.' },
                  { area: 'Handheld Move', what: 'Stock can be moved into staging.' },
                ],
                try_it: ['Create a staging location', 'Move an LPN into it'],
                checklist: [
                  { item: 'Staging can be created', result: 'passed' },
                  { item: 'Moved on a real device', result: 'not_checked', note: 'No device here' },
                ],
                left_out: ['Counting staging locations'],
              },
            },
          ],
          model: 'm',
          at: '',
        },
      ],
    };
    show('/builder/c1');
    const card = (await screen.findByText('Change summary')).closest('.summary-card') as HTMLElement;
    expect(card).toHaveTextContent('Staging is a new location type, ready to try.');
    expect(card).toHaveTextContent('2 parts of the WMS changed · 1 passed, 1 not checked');
    // The message around it is formatted, not shown with its asterisks.
    expect(screen.getByText('Staging', { selector: 'strong' })).toBeInTheDocument();
    expect(screen.getByText('one', { selector: 'li' })).toBeInTheDocument();

    await user.click(within(card).getByRole('button', { name: 'Open summary' }));
    const page = screen.getByRole('dialog', { name: 'Ask for the temperature when receiving' });
    expect(within(page).getByRole('heading', { name: 'What changed' })).toBeInTheDocument();
    expect(page).toHaveTextContent('Locations pageStaging is in the type list.');
    expect(within(page).getByRole('heading', { name: 'How to try it' })).toBeInTheDocument();
    expect(page).toHaveTextContent('Moved on a real deviceNo device hereNot checked');
    expect(page).toHaveTextContent('Counting staging locations');
    await user.click(within(page).getAllByRole('button', { name: 'Close' }).at(-1)!);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    // Steps list doesn't show the summary as a step.
    expect(screen.queryByText(/report_change/)).not.toBeInTheDocument();
  });

  it('tells the App Builder you have looked, once the agent has finished', async () => {
    show('/builder/c1');
    await screen.findByRole('list', { name: 'Conversation' });
    await waitFor(() => expect(seen).toEqual(['/api/builder/changes/c1/seen']));
  });

  it('shows people who aren\'t developers no developer mode or details', async () => {
    current = detail(false, { developer: false, files: [], branch: null as unknown as string });
    show('/builder/c1');
    await screen.findByRole('list', { name: 'Conversation' });
    expect(screen.getByText('Looked through the WMS')).toBeInTheDocument();
    expect(screen.queryByLabelText(/Developer mode/)).not.toBeInTheDocument();
    expect(screen.queryByText('Developer details')).not.toBeInTheDocument();
  });

  it('says what the agent is doing in its own plain words', async () => {
    const base = detail(true, { developer: false });
    current = {
      ...base,
      entries: [
        base.entries[0],
        {
          seq: 2,
          role: 'AGENT',
          blocks: [
            { type: 'tool_call', id: 'p1', name: 'read_file', input: { purpose: 'Checking how locations are set up today' } },
            { type: 'tool_call', id: 'p2', name: 'search_code', input: { purpose: 'Checking how locations are set up today' } },
            { type: 'tool_call', id: 'p3', name: 'edit_file', input: { purpose: 'Adding Staging to the location types' } },
            { type: 'tool_call', id: 'p4', name: 'run_checks', input: { purpose: 'Making sure receiving still works', which: 'backend' } },
          ],
          model: null,
          at: '',
        },
        {
          seq: 3,
          role: 'RESULTS',
          blocks: [{ type: 'tool_result', callId: 'p4', content: 'passed', error: false }],
          model: null,
          at: '',
        },
      ],
    };
    show('/builder/c1');
    const conversation = await screen.findByRole('list', { name: 'Conversation' });
    expect(conversation).toHaveTextContent(
      'Checking how locations are set up todayAdding Staging to the location typesMaking sure receiving still worksThe checks passed.',
    );
    expect(screen.getByRole('status')).toHaveTextContent('Working on it: Making sure receiving still works…');
  });

  it('puts a run of steps in one bubble, naming the parts of the WMS they were in', async () => {
    const user = userEvent.setup();
    const base = detail(false, { developer: false });
    const step = (seq: number, name: string, area: string) => ({
      seq,
      role: 'AGENT' as const,
      blocks: [{ type: 'tool_call' as const, id: `s${seq}`, name, input: { area } }],
      model: null,
      at: '',
    });
    current = {
      ...base,
      entries: [
        base.entries[0],
        step(2, 'read_file', 'locations'),
        step(3, 'search_code', 'handheld screens'),
        step(4, 'read_file', 'locations'),
        step(5, 'edit_file', 'locations'),
        step(6, 'edit_file', 'handheld screens'),
        ...Array.from({ length: 6 }, (_, i) => ({
          seq: 10 + i,
          role: 'AGENT' as const,
          blocks: [{ type: 'tool_call' as const, id: `t${i}`, name: 'read_file', input: { purpose: `Checking rule ${i + 1}` } }],
          model: null,
          at: '',
        })),
        { seq: 20, role: 'AGENT', blocks: [{ type: 'text', text: 'Here is where I got to.' }], model: null, at: '' },
      ],
    };
    show('/builder/c1');
    const conversation = await screen.findByRole('list', { name: 'Conversation' });
    const bubbles = within(conversation).getAllByRole('listitem').filter((li) => li.classList.contains('turn'));
    expect(bubbles).toHaveLength(3);
    expect(bubbles[1]).toHaveTextContent('Looked at locations and handheld screens');
    expect(bubbles[1]).toHaveTextContent('Changed locations and handheld screens');
    expect(bubbles[1]).toHaveTextContent('Checking rule 4');
    expect(bubbles[1]).not.toHaveTextContent('Checking rule 5');
    await user.click(within(bubbles[1]).getByRole('button', { name: 'Show 2 more' }));
    expect(bubbles[1]).toHaveTextContent('Checking rule 6');
    expect(bubbles[2]).toHaveTextContent('Here is where I got to.');
  });
});
