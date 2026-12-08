import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { App } from './App';
import type { ChangeDetail, ChangeLine, Dashboard, Environment, FeatureReport, Session } from './api';

const ME = { id: 'a1', userId: 'RND1', name: 'Riley R&D' };

const ACME: Environment = {
  id: 'e1',
  customer: 'Acme Foods',
  name: 'Builder',
  url: 'https://wms-builder.onrender.com',
  builder: true,
  lastSyncedAt: '2026-12-07T12:00:00Z',
  lastProblem: null,
  createdAt: '2026-12-01T10:00:00Z',
  createdBy: 'RND1',
  changes: 2,
  accepted: 1,
  summaries: 1,
};

const LINES: ChangeLine[] = [
  {
    id: 'c1',
    number: 'CR-000001',
    title: 'Record temperatures when receiving',
    status: 'ACCEPTED',
    requestedBy: 'BOSS',
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-07T11:00:00Z',
    acceptedAt: '2026-12-07T11:00:00Z',
    acceptedBy: 'BOSS',
    summaryState: 'READY',
    hasSummary: true,
  },
  {
    id: 'c2',
    number: 'CR-000002',
    title: 'Still being drafted',
    status: 'DRAFTING',
    requestedBy: 'ANNA',
    createdAt: '2026-12-06T10:00:00Z',
    updatedAt: '2026-12-06T11:00:00Z',
    acceptedAt: null,
    acceptedBy: null,
    summaryState: null,
    hasSummary: false,
  },
];

const DETAIL: ChangeDetail = {
  ...LINES[0],
  environmentId: 'e1',
  customer: 'Acme Foods',
  environment: 'Builder',
  syncedAt: '2026-12-07T12:00:00Z',
  summary: {
    state: 'READY',
    by: 'BOSS',
    at: '2026-12-07T11:30:00Z',
    problem: null,
    summary: {
      overview: 'Receivers record the temperature of chilled items.',
      built: [{ area: 'Handheld Receiving', what: 'Asks for the temperature of chilled items.' }],
      implement: ['Train the receivers.'],
      test: [{ scenario: 'Receive a chilled item', steps: ['Receive an ASN with a chilled item'], expect: 'It asks for the temperature.' }],
      notes: ["Frozen items aren't included."],
    },
  },
};

const DASHBOARD: Dashboard = {
  grouping: { available: true, running: false, waiting: 0, problem: null },
  totals: { features: 2, changeRequests: 3, environments: 2, customers: 2, cost: 3.6 },
  areas: [
    {
      area: 'Receiving',
      features: [
        {
          id: 'f1',
          area: 'Receiving',
          name: 'Temperatures of chilled goods at receiving',
          problem: 'Chilled goods must be checked when they arrive.',
          environments: 2,
          customers: 2,
          changeRequests: 2,
          averageCost: 1.5,
          averageTokens: 315_000,
          lastAccepted: '2026-12-07T10:00:00Z',
        },
      ],
    },
    {
      area: 'Picking',
      features: [
        {
          id: 'f2',
          area: 'Picking',
          name: 'Short picks with a reason',
          problem: 'Pickers need to say why they picked short.',
          environments: 1,
          customers: 1,
          changeRequests: 1,
          averageCost: 0.6,
          averageTokens: 110_000,
          lastAccepted: '2026-12-07T10:00:00Z',
        },
      ],
    },
  ],
};

const FEATURE: FeatureReport = {
  id: 'f1',
  area: 'Receiving',
  name: 'Temperatures of chilled goods at receiving',
  problem: 'Chilled goods must be checked when they arrive.',
  environments: 2,
  customers: 2,
  changeRequests: [
    { id: 'c1', number: 'CR-000001', title: 'Record temperatures when receiving', environmentId: 'e1', customer: 'Acme Foods', environment: 'Builder', createdAt: '2026-12-05T10:00:00Z', acceptedAt: '2026-12-07T10:00:00Z', acceptedBy: 'BOSS', inputTokens: 400_000, outputTokens: 20_000, cost: 2, hasSummary: true },
    { id: 'c9', number: 'CR-000004', title: 'Capture cold-chain temperatures', environmentId: 'e2', customer: 'Bolt Logistics', environment: 'Production', createdAt: '2026-12-03T10:00:00Z', acceptedAt: '2026-12-07T10:00:00Z', acceptedBy: 'KIM', inputTokens: 200_000, outputTokens: 10_000, cost: 1, hasSummary: false },
  ],
  requirements: [
    {
      requirement: 'Receiving asks for the temperature of chilled items',
      detail: 'Only for items marked chilled',
      from: [
        { changeId: 'c1', number: 'CR-000001', customer: 'Acme Foods', environment: 'Builder' },
        { changeId: 'c9', number: 'CR-000004', customer: 'Bolt Logistics', environment: 'Production' },
      ],
    },
    { requirement: 'A temperature out of range stops the receipt', detail: null, from: [{ changeId: 'c1', number: 'CR-000001', customer: 'Acme Foods', environment: 'Builder' }] },
  ],
  parts: [{ area: 'Handheld Receiving', what: 'Asks for the temperature.', number: 'CR-000001' }],
  size: { averageInputTokens: 300_000, averageOutputTokens: 15_000, averageCost: 1.5, totalCost: 3, smallestCost: 1, largestCost: 2, costKnownFor: 2, averageDaysToAccept: 3 },
  firstAccepted: '2026-12-07T10:00:00Z',
  lastAccepted: '2026-12-07T10:00:00Z',
};

let dashboard: Dashboard;
let session: Session;
let sent: { method: string; path: string; body: unknown }[];

function show(path = '/') {
  render(
    <MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <App />
    </MemoryRouter>,
  );
}

beforeEach(() => {
  session = { signedIn: ME, setupNeeded: false, setupKeyNeeded: false };
  dashboard = DASHBOARD;
  sent = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string, init: RequestInit = {}) => {
      const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
      const method = init.method ?? 'GET';
      if (method !== 'GET') sent.push({ method, path, body: init.body ? JSON.parse(String(init.body)) : null });
      if (path === '/api/session' && method === 'GET') return json(session);
      if (path === '/api/setup') {
        session = { signedIn: ME, setupNeeded: false, setupKeyNeeded: false };
        return json(session);
      }
      if (path === '/api/session' && method === 'POST') {
        const body = JSON.parse(String(init.body));
        if (body.password !== 'right-password-1') return json({ detail: "That user ID and password don't match" }, 401);
        session = { signedIn: ME, setupNeeded: false, setupKeyNeeded: false };
        return json(session);
      }
      if (path === '/api/environments' && method === 'GET') return json([ACME]);
      if (path === '/api/environments' && method === 'POST') {
        return json({ detail: 'That key can\'t be used', errors: { key: 'use the environment\'s marketplace key: at least 20 characters' } }, 400);
      }
      if (path === '/api/environments/e1') return json(ACME);
      if (path === '/api/environments/e1/changes') return json(LINES);
      if (path === '/api/environments/e1/sync') return json(ACME);
      if (path === '/api/changes/c1') return json(DETAIL);
      if (path === '/api/dashboard') return json(dashboard);
      if (path === '/api/features/f1') return json(FEATURE);
      if (path === '/api/features/regroup') {
        dashboard = { ...DASHBOARD, grouping: { ...DASHBOARD.grouping, running: true, waiting: 3 } };
        return json(dashboard, 202);
      }
      return json({ detail: 'Not here' }, 404);
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Marketplace', () => {
  it('makes the first administrator, with the setup key where it is needed', async () => {
    const user = userEvent.setup();
    session = { signedIn: null, setupNeeded: true, setupKeyNeeded: true };
    show();
    const form = await screen.findByRole('form', { name: 'Set up the marketplace' });
    await user.type(within(form).getByLabelText('Your name'), 'Riley R&D');
    await user.type(within(form).getByLabelText('User ID'), 'rnd1');
    await user.type(within(form).getByLabelText('Password'), 'right-password-1');
    await user.type(within(form).getByLabelText('Setup key'), 'the-setup-key-from-render');
    await user.click(within(form).getByRole('button', { name: 'Set up' }));
    expect(sent[0]).toEqual({
      method: 'POST',
      path: '/api/setup',
      body: { name: 'Riley R&D', userId: 'rnd1', password: 'right-password-1', setupKey: 'the-setup-key-from-render' },
    });
    expect(await screen.findByRole('heading', { name: 'Features' })).toBeInTheDocument();
  });

  it('signs in, and says when the password is wrong', async () => {
    const user = userEvent.setup();
    session = { signedIn: null, setupNeeded: false, setupKeyNeeded: false };
    show();
    const form = await screen.findByRole('form', { name: 'Sign in' });
    await user.type(within(form).getByLabelText('User ID'), 'rnd1');
    await user.type(within(form).getByLabelText('Password'), 'wrong');
    await user.click(within(form).getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent("That user ID and password don't match");
    await user.clear(within(form).getByLabelText('Password'));
    await user.type(within(form).getByLabelText('Password'), 'right-password-1');
    await user.click(within(form).getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByText('Riley R&D')).toBeInTheDocument();
  });

  it('lists customer environments by customer, with their change requests and summaries counted', async () => {
    show('/environments');
    const acme = await screen.findByRole('region', { name: 'Acme Foods' });
    const card = within(acme).getByRole('link', { name: /Builder/ });
    expect(card).toHaveAttribute('href', '/environments/e1');
    expect(card).toHaveTextContent('2 change requests');
    expect(card).toHaveTextContent('1 accepted');
    expect(card).toHaveTextContent('1 summaries');
  });

  it('says what is wrong with an environment before adding it', async () => {
    const user = userEvent.setup();
    show('/environments');
    await user.click(await screen.findByRole('button', { name: 'Add environment' }));
    const form = screen.getByRole('form', { name: 'Add environment' });
    await user.type(within(form).getByLabelText('Customer'), 'Acme Foods');
    await user.type(within(form).getByLabelText('Environment'), 'Production');
    await user.type(within(form).getByLabelText('Address'), 'https://acme.example.com');
    await user.type(within(form).getByLabelText('Marketplace key'), 'short');
    await user.click(within(form).getByRole('button', { name: 'Add and read it' }));
    expect(await within(form).findByText("use the environment's marketplace key: at least 20 characters")).toBeInTheDocument();
    expect(sent[0]).toMatchObject({ method: 'POST', path: '/api/environments', body: { customer: 'Acme Foods', key: 'short' } });
  });

  it("shows an environment's accepted change requests first, and all of them when asked", async () => {
    const user = userEvent.setup();
    show('/environments/e1');
    const table = await screen.findByRole('table', { name: 'Change requests' });
    expect(within(table).getByRole('link', { name: 'Record temperatures when receiving' })).toHaveAttribute('href', '/changes/c1');
    expect(within(table).queryByText('Still being drafted')).not.toBeInTheDocument();
    expect(within(table).getByText('Written')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'All' }));
    expect(within(screen.getByRole('table', { name: 'Change requests' })).getByText('Still being drafted')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Search change requests'), 'anna');
    expect(screen.getByRole('table', { name: 'Change requests' })).not.toHaveTextContent('Record temperatures');
    await user.click(screen.getByRole('button', { name: 'Read it now' }));
    expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/environments/e1/sync', body: null });
  });

  it("shows a change request's final summary in business terms", async () => {
    show('/changes/c1');
    expect(await screen.findByRole('heading', { name: 'Record temperatures when receiving' })).toBeInTheDocument();
    expect(screen.getByText('CR-000001 · Change request summary')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Acme Foods · Builder/ })).toHaveAttribute('href', '/environments/e1');
    expect(screen.getByText('Receivers record the temperature of chilled items.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'What was built' })).toBeInTheDocument();
    expect(screen.getByText('Handheld Receiving')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'How to put it to use' })).toBeInTheDocument();
    expect(screen.getByText('Train the receivers.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'How to test it' })).toBeInTheDocument();
    expect(screen.getByText(/It asks for the temperature\./)).toBeInTheDocument();
    expect(screen.getByText("Frozen items aren't included.")).toBeInTheDocument();
  });

  it('shows the features customers built, by area, with how many environments built each', async () => {
    const user = userEvent.setup();
    show();
    const receiving = await screen.findByRole('region', { name: /Receiving/ });
    const card = within(receiving).getByRole('link', { name: /Temperatures of chilled goods at receiving/ });
    expect(card).toHaveAttribute('href', '/features/f1');
    expect(card).toHaveTextContent('2 environments');
    expect(card).toHaveTextContent('2 customers');
    expect(card).toHaveTextContent('About $1.50 and 315k tokens to build each');
    expect(screen.getByRole('region', { name: /Picking/ })).toHaveTextContent('Short picks with a reason');
    expect(screen.getByLabelText('Totals')).toHaveTextContent('$3.60');

    // Grouping again from the start is confirmed first.
    await user.click(screen.getByRole('button', { name: 'Group all again' }));
    expect(sent).toHaveLength(0);
    await user.click(within(screen.getByRole('group', { name: 'Confirm grouping again' })).getByRole('button', { name: 'Group all again' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/features/regroup', body: null });
    expect(await screen.findByText(/Grouping change requests into features: 3 change requests to go/)).toBeInTheDocument();
  });

  it('says why features need Claude when it is not set up', async () => {
    dashboard = { ...DASHBOARD, grouping: { available: false, running: false, waiting: 3, problem: null }, areas: [] };
    show();
    expect(await screen.findByRole('alert')).toHaveTextContent('Set ANTHROPIC_API_KEY on wms-marketplace');
    expect(screen.queryByRole('button', { name: 'Group all again' })).not.toBeInTheDocument();
  });

  it("reports on a feature: who built it, the requirements it covers, and what it takes to build", async () => {
    show('/features/f1');
    expect(await screen.findByRole('heading', { name: 'Temperatures of chilled goods at receiving' })).toBeInTheDocument();
    const facts = screen.getByLabelText('Feature facts');
    expect(facts).toHaveTextContent('2Environments that built it2 customers');
    expect(facts).toHaveTextContent('$1.50Average cost to build');
    expect(facts).toHaveTextContent('315kAverage tokens300k in · 15k out');
    expect(facts).toHaveTextContent('3.0Days from asked to accepted');

    const requirements = screen.getByRole('table', { name: 'Functional requirements' });
    const shared = within(requirements).getByText('Receiving asks for the temperature of chilled items').closest('tr')!;
    expect(within(shared as HTMLElement).getByRole('link', { name: 'Acme Foods CR-000001' })).toHaveAttribute('href', '/changes/c1');
    expect(within(shared as HTMLElement).getByRole('link', { name: 'Bolt Logistics CR-000004' })).toHaveAttribute('href', '/changes/c9');
    expect(requirements).toHaveTextContent('Only for items marked chilled');

    const changes = screen.getByRole('table', { name: 'Change requests in this feature' });
    expect(within(changes).getByRole('link', { name: 'CR-000004 Capture cold-chain temperatures' })).toHaveAttribute('href', '/changes/c9');
    expect(changes).toHaveTextContent('Bolt Logistics');
    expect(screen.getByText('Where it changes the WMS')).toBeInTheDocument();
    expect(screen.getByText(/real cost is lower/)).toBeInTheDocument();
  });
});
