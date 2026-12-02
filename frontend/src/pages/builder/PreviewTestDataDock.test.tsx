import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { TestData } from '../../api/builder';
import { PreviewTestDataDock } from './PreviewTestDataDock';

let status: { preview: boolean; testData: boolean; developer: boolean } | null;
let current: TestData;
let sent: { method: string; path: string; body: unknown }[];

const PLANNED: TestData = {
  state: 'PLANNED',
  notes: [{ from: 'PERSON', text: '3 orders for KPI Test, shipped', at: '' }],
  plan: {
    summary: 'Three KPI Test orders, then shipped.',
    steps: [
      { number: 1, says: 'Order 1 for KPI Test', request: 'POST /api/orders', outcome: null, result: null, waitMinutes: null },
      { number: 2, says: 'Order 2 for KPI Test', request: 'POST /api/orders', outcome: null, result: null, waitMinutes: null },
    ],
    then: 'Pick, pack and ship them.',
  },
};

beforeEach(() => {
  status = { preview: true, testData: true, developer: false };
  current = { state: 'IDLE', notes: [], plan: null };
  sent = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string, init: RequestInit = {}) => {
      const json = (body: unknown, code = 200) => new Response(JSON.stringify(body), { status: code });
      const method = init.method ?? 'GET';
      if (path === '/api/preview') {
        return status ? json(status) : json({ detail: "This isn't an App Builder preview" }, 404);
      }
      if (method === 'GET') return json(current);
      sent.push({ method, path, body: init.body ? JSON.parse(String(init.body)) : null });
      if (path === '/api/preview/test-data') current = { ...current, state: 'PLANNING' };
      if (path.endsWith('/approve')) current = { ...current, state: 'MAKING' };
      if (path.endsWith('/discard')) current = { ...current, state: 'IDLE', plan: null };
      return json(current, 202);
    }),
  );
});

afterEach(() => {
  window.sessionStorage.clear();
  vi.unstubAllGlobals();
});

describe('Make test data inside a preview', () => {
  it('shows nothing where the WMS isn\'t a preview', async () => {
    status = null;
    const { container } = render(<PreviewTestDataDock />);
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalledWith('/api/preview', expect.anything()));
    expect(container).toBeEmptyDOMElement();
  });

  it('shows nothing to someone who can\'t use the App Builder', async () => {
    status = { preview: true, testData: false, developer: false };
    const { container } = render(<PreviewTestDataDock />);
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('plans data from plain words beside the preview, makes it once approved, and offers to show it', async () => {
    const user = userEvent.setup();
    render(<PreviewTestDataDock />);
    await user.click(await screen.findByRole('button', { name: 'Make test data' }));
    const dock = await screen.findByRole('complementary', { name: 'Test data for this preview' });
    await user.type(within(dock).getByLabelText('Describe the test data'), '3 orders for KPI Test, shipped');
    await user.click(within(dock).getByRole('button', { name: 'Plan it' }));
    expect(sent[0]).toEqual({ method: 'POST', path: '/api/preview/test-data', body: { text: '3 orders for KPI Test, shipped' } });
    expect(await within(dock).findByText('Working out what to make…')).toBeInTheDocument();

    current = PLANNED;
    expect(await within(dock).findByText('Three KPI Test orders, then shipped.', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(within(dock).getByText(/Then: Pick, pack and ship them\./)).toBeInTheDocument();
    // Not a developer: how each step is made stays out of sight.
    expect(within(dock).queryByText('POST /api/orders')).not.toBeInTheDocument();
    await user.click(within(dock).getByRole('button', { name: 'Make this data' }));
    expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/preview/test-data/approve', body: null });
    expect(await within(dock).findByText('Making it…')).toBeInTheDocument();

    current = {
      ...PLANNED,
      state: 'IDLE',
      plan: { ...PLANNED.plan!, steps: PLANNED.plan!.steps.map((s) => ({ ...s, outcome: 'DONE' as const })) },
    };
    expect(await within(dock).findByText('Made. Load the screen again to see it.', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(within(dock).getByRole('button', { name: 'Refresh' })).toBeInTheDocument();
  });

  it('stays open across page loads, and closes', async () => {
    const user = userEvent.setup();
    const first = render(<PreviewTestDataDock />);
    await user.click(await screen.findByRole('button', { name: 'Make test data' }));
    expect(await screen.findByRole('complementary', { name: 'Test data for this preview' })).toBeInTheDocument();
    first.unmount();

    render(<PreviewTestDataDock />);
    expect(await screen.findByRole('complementary', { name: 'Test data for this preview' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Close test data' }));
    expect(screen.getByRole('button', { name: 'Make test data' })).toBeInTheDocument();
  });

  it('lets a plan be turned down', async () => {
    const user = userEvent.setup();
    current = PLANNED;
    status = { preview: true, testData: true, developer: true };
    render(<PreviewTestDataDock />);
    await user.click(await screen.findByRole('button', { name: 'Make test data' }));
    // A developer sees how each step is made.
    expect((await screen.findAllByText('POST /api/orders')).length).toBe(2);
    await user.click(screen.getByRole('button', { name: 'Not this' }));
    expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/preview/test-data/discard', body: null });
    await waitFor(() => expect(screen.queryByText('Three KPI Test orders, then shipped.')).not.toBeInTheDocument());
  });
});
