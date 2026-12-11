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
  const { pathname, search } = useLocation();
  return <p data-testid="where">{pathname + search}</p>;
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

  it('shows on-time shipping as a percentage, with no bar on days nothing was due', async () => {
    const percentDays = days.map((d, i) => ({
      ...d,
      value: i === 5 ? null : i === 13 ? 90 : 100,
      note: i === 5 ? 'No orders with a ship date shipped' : i === 13 ? '18 of 20 orders on time' : '4 of 4 orders on time',
    }));
    const OUTBOUND: Dashboard = {
      ...INBOUND,
      id: 'outbound',
      title: 'outbound',
      figures: [
        { key: 'on-time-today', label: 'On time today', value: 67, unit: '%', hint: '4 of 6 orders on time', tone: 'NEUTRAL', link: '/outbound/orders' },
        { key: 'on-time-week', label: 'On time, last 7 days', value: 94, unit: '%', hint: '47 of 50 orders on time', tone: 'NEUTRAL', link: '/outbound/orders' },
        { key: 'none', label: 'Nothing due', value: null, unit: '%', hint: 'No orders were due to ship', tone: 'NEUTRAL', link: null },
      ],
      charts: [{ key: 'on-time', title: 'On-time shipping, last 14 days', kind: 'PERCENT_DAYS', unit: '%', points: percentDays }],
    };
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(OUTBOUND), { status: 200 })));
    const user = userEvent.setup();
    show('/reporting/dashboards/outbound');

    const figures = await screen.findByRole('region', { name: 'outbound figures' });
    expect(within(figures).getByRole('link', { name: /On time today/ })).toHaveTextContent('On time today67%4 of 6 orders on time');
    const onTime = within(figures).getByRole('link', { name: /On time, last 7 days/ });
    expect(onTime).toHaveTextContent('On time, last 7 days94%47 of 50 orders on time');
    expect(onTime).toHaveAttribute('href', '/outbound/orders');
    expect(within(figures).getByText('Nothing due').parentElement).toHaveTextContent('Nothing due—No orders were due');

    const card = screen.getByRole('region', { name: 'On-time shipping, last 14 days' });
    expect(within(card).getByText('100%')).toBeInTheDocument();
    await user.hover(within(card).getByLabelText(/90%, 18 of 20 orders on time/));
    expect(within(card).getByRole('status')).toHaveTextContent('90%18 of 20 orders on time');
    expect(within(card).getByLabelText(/No orders with a ship date shipped/)).toBeInTheDocument();
    expect(card.querySelectorAll('.viz-bar')).toHaveLength(13);

    await user.click(within(card).getByRole('button', { name: 'Show table' }));
    const table = within(card).getByRole('table');
    expect(table).toHaveTextContent('Percent');
    expect(table).toHaveTextContent('90%18 of 20 orders on time');
    expect(table).toHaveTextContent('—No orders with a ship date shipped');
  });

  it('shows the fill rate and short picks, and opens a short-picked item in Inventory by Item', async () => {
    const OUTBOUND: Dashboard = {
      ...INBOUND,
      id: 'outbound',
      title: 'outbound',
      figures: [
        { key: 'fill-rate-week', label: 'Order fill rate, last 7 days', value: 90, unit: '%', hint: '18 of 20 orders shipped complete', tone: 'NEUTRAL', link: '/outbound/orders' },
        { key: 'short-picks-week', label: 'Short picks, last 7 days', value: 3, unit: 'pick lines', hint: '12 EA missing', tone: 'WARNING', link: '/picking/tasks' },
      ],
      charts: [],
      attention: [
        {
          key: 'most-short',
          title: 'Most picked short, last 7 days',
          empty: 'Nothing was picked short.',
          rows: [
            { title: 'SKU-100 · Blue widget', subtitle: '7 EA missing from 2 locations', detail: '2 times', tone: 'WARNING', link: '/inventory/by-item?q=SKU-100' },
          ],
        },
      ],
    };
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(OUTBOUND), { status: 200 })));
    const user = userEvent.setup();
    show('/reporting/dashboards/outbound');

    const figures = await screen.findByRole('region', { name: 'outbound figures' });
    expect(within(figures).getByRole('link', { name: /Order fill rate/ })).toHaveTextContent(
      'Order fill rate, last 7 days90%18 of 20 orders shipped complete',
    );
    expect(within(figures).getByRole('link', { name: /Short picks/ })).toHaveTextContent('Short picks, last 7 days3 pick lines12 EA missing');

    const list = screen.getByRole('region', { name: 'Most picked short, last 7 days' });
    expect(list).toHaveTextContent('SKU-100 · Blue widget7 EA missing from 2 locations2 times');
    await user.click(within(list).getByRole('link'));
    expect(screen.getByTestId('where')).toHaveTextContent('/inventory/by-item?q=SKU-100');
  });

  it('chooses round numbers for the axis', () => {
    expect(ticks(340)).toEqual([0, 200, 400]);
    expect(ticks(7)).toEqual([0, 5, 10]);
    expect(ticks(0)).toEqual([0, 1]);
  });
});
