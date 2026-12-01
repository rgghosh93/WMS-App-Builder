import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Dashboard } from '../../api/dashboards';
import { ticks } from './DashboardCharts';
import { DashboardsPage } from './DashboardsPage';

const days = Array.from({ length: 14 }, (_, i) => {
  const day = new Date(Date.UTC(2026, 10, 18 + i)).toISOString().slice(0, 10);
  return { label: i === 13 ? 'Today' : `${18 + i} Nov`, day, value: i === 13 ? 340 : i * 10 };
});

const INBOUND: Dashboard = {
  id: 'inbound',
  title: 'Inbound',
  asOf: '2026-12-01T15:00:00Z',
  figures: [
    { key: 'expected', label: 'ASNs expected', value: 12, unit: 'ASNs', hint: 'Announced, not started', tone: 'NEUTRAL', link: '/inbound/asns' },
    { key: 'late', label: 'Late ASNs', value: 2, unit: 'ASNs', hint: 'Past their expected date', tone: 'WARNING', link: '/inbound/asns' },
    { key: 'received-today', label: 'Received today', value: 1250, unit: 'units', hint: 'Units received since midnight', tone: 'NEUTRAL', link: null },
  ],
  charts: [
    { key: 'received', title: 'Units received, last 14 days', kind: 'DAYS', unit: 'units', points: days },
    {
      key: 'stages',
      title: 'Open orders by stage',
      kind: 'BARS',
      unit: 'orders',
      points: [
        { label: 'New', day: null, value: 5 },
        { label: 'Picking', day: null, value: 2 },
      ],
    },
  ],
  attention: [
    {
      key: 'late-asns',
      title: 'Late ASNs',
      empty: 'No ASNs are late.',
      rows: [
        { title: 'ASN-0001 · Acme', subtitle: '40 of 100 units received · expected 28 Nov', detail: '3 days late', tone: 'CRITICAL', link: '/inbound/asns/a1' },
      ],
    },
    { key: 'oldest-putaway', title: 'Waiting longest for put-away', empty: 'Nothing is waiting to be put away.', rows: [] },
  ],
};

let asked: string[];

function Where() {
  return <p data-testid="where">{useLocation().pathname}</p>;
}

function show(path: string) {
  render(
    <MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <Routes>
        <Route path="/reporting/dashboards" element={<DashboardsPage />} />
        <Route path="/reporting/dashboards/:id" element={<DashboardsPage />} />
        <Route path="*" element={<Where />} />
      </Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  asked = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (path: string) => {
      asked.push(path);
      const id = path.split('/').pop()!;
      return new Response(JSON.stringify({ ...INBOUND, id, title: id }), { status: 200 });
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Dashboards', () => {
  it('opens on inbound, with a tab for each area', async () => {
    show('/reporting/dashboards');
    const tabs = within(screen.getByRole('navigation', { name: 'Dashboards' })).getAllByRole('link');
    expect(tabs.map((t) => t.textContent)).toEqual(['Inbound', 'Outbound', 'Inventory Control', 'Replenishment']);
    await screen.findByRole('region', { name: 'inbound figures' });
    expect(asked).toEqual(['/api/dashboards/inbound']);
  });

  it('shows headline figures, saying in words which want attention', async () => {
    show('/reporting/dashboards/inbound');
    const figures = await screen.findByRole('region', { name: 'inbound figures' });
    const late = within(figures).getByRole('link', { name: /Late ASNs/ });
    expect(late).toHaveTextContent('Late ASNs2 ASNsPast their expected dateNeeds attention');
    expect(late).toHaveAttribute('href', '/inbound/asns');
    expect(within(figures).getByText('1,250')).toBeInTheDocument();
  });

  it('draws the charts, with their figures on hover and as a table', async () => {
    const user = userEvent.setup();
    show('/reporting/dashboards/inbound');
    const card = await screen.findByRole('region', { name: 'Units received, last 14 days' });
    await user.hover(within(card).getByLabelText(/340 units/));
    expect(within(card).getByRole('status')).toHaveTextContent('340 units');
    await user.click(within(card).getByRole('button', { name: 'Show table' }));
    expect(within(card).getByRole('table')).toHaveTextContent('340');

    const stages = screen.getByRole('list', { name: 'Open orders by stage' });
    expect(within(stages).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['New5', 'Picking2']);
  });

  it('lists what needs attention, and says when nothing does', async () => {
    const user = userEvent.setup();
    show('/reporting/dashboards/inbound');
    const late = await screen.findByRole('region', { name: 'Late ASNs' });
    expect(late).toHaveTextContent('ASN-0001 · Acme40 of 100 units received · expected 28 Nov3 days late');
    expect(screen.getByRole('region', { name: 'Waiting longest for put-away' })).toHaveTextContent('Nothing is waiting to be put away.');
    await user.click(within(late).getByRole('link'));
    expect(screen.getByTestId('where')).toHaveTextContent('/inbound/asns/a1');
  });

  it('goes to another area', async () => {
    const user = userEvent.setup();
    show('/reporting/dashboards/inbound');
    await screen.findByRole('region', { name: 'inbound figures' });
    await user.click(screen.getByRole('link', { name: 'Replenishment' }));
    await screen.findByRole('region', { name: 'replenishment figures' });
    expect(asked.at(-1)).toBe('/api/dashboards/replenishment');
  });

  it('chooses round numbers for the axis', () => {
    expect(ticks(340)).toEqual([0, 200, 400]);
    expect(ticks(7)).toEqual([0, 5, 10]);
    expect(ticks(0)).toEqual([0, 1]);
  });
});
