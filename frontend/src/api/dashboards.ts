import { request } from './http';

export type Tone = 'NEUTRAL' | 'GOOD' | 'WARNING' | 'CRITICAL';

/** A headline number, and the page that lists what it counts. */
export interface Figure {
  key: string;
  label: string;
  /** Null when there is nothing to work it out from, like a percentage of no orders. */
  value: number | null;
  unit: string;
  hint: string;
  tone: Tone;
  link: string | null;
}

/** One bar: a day, or a kind of thing. */
export interface Point {
  label: string;
  /** For a chart of days: which day, as yyyy-mm-dd. */
  day: string | null;
  /** Null for no bar at all, like a percentage on a day with nothing to count. */
  value: number | null;
  /** What is behind the value, like "18 of 20 orders on time". */
  note?: string | null;
}

export interface Chart {
  key: string;
  title: string;
  /**
   * DAYS: a value for each of the last days, today last. BARS: a value per kind of thing, in the order given.
   * PERCENT_DAYS: a percentage (out of 100) for each of the last days, none on days with nothing to count.
   */
  kind: 'DAYS' | 'BARS' | 'PERCENT_DAYS';
  unit: string;
  points: Point[];
}

/** Something that wants looking at. */
export interface AttentionRow {
  title: string;
  subtitle: string;
  detail: string;
  tone: Tone;
  link: string | null;
}

export interface Attention {
  key: string;
  title: string;
  /** What to say when nothing wants looking at. */
  empty: string;
  rows: AttentionRow[];
}

/** An operational dashboard for the facility the person is working in. */
export interface Dashboard {
  id: string;
  title: string;
  asOf: string;
  figures: Figure[];
  charts: Chart[];
  attention: Attention[];
}

export interface DashboardListing {
  id: string;
  title: string;
}

export function listDashboards(signal?: AbortSignal): Promise<DashboardListing[]> {
  return request('/api/dashboards', { signal });
}

/** How many days the day-by-day charts can cover. */
export const PERIODS = [14, 30, 90] as const;
export type Period = (typeof PERIODS)[number];

export function getDashboard(id: string, signal?: AbortSignal, days: Period = 14): Promise<Dashboard> {
  return request(days === 14 ? `/api/dashboards/${id}` : `/api/dashboards/${id}?days=${days}`, { signal });
}
