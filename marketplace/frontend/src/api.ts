/** An error response from the marketplace's API, with messages per request field if there are any. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly fieldErrors: Record<string, string> = {},
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

/** Fired when the server says nobody is signed in any more. */
export const SIGNED_OUT = 'marketplace:signed-out';

export async function request<T>(url: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (init.body && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
  headers.set('Accept', 'application/json');
  let response: Response;
  try {
    response = await fetch(url, { ...init, headers });
  } catch (error) {
    if (init.signal?.aborted) throw error;
    throw new Error("Can't reach the marketplace. Check that you are connected, then try again.");
  }
  if (!response.ok) {
    let problem: { detail?: string; title?: string; errors?: Record<string, string> } = {};
    try {
      problem = await response.json();
    } catch {
      // not JSON
    }
    if (response.status === 401 && !url.startsWith('/api/session') && !url.startsWith('/api/setup')) {
      window.dispatchEvent(new Event(SIGNED_OUT));
    }
    throw new ApiError(response.status, problem.detail ?? problem.title ?? `Request failed (HTTP ${response.status})`, problem.errors ?? {});
  }
  if (response.status === 204) return undefined as T;
  return response.json();
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : 'Something went wrong';
}

export function fieldErrors(error: unknown): Record<string, string> {
  return error instanceof ApiError ? error.fieldErrors : {};
}

// --- Signing in -------------------------------------------------------------------------------------------------------

export interface SignedIn {
  id: string;
  userId: string;
  name: string;
}

export interface Session {
  signedIn: SignedIn | null;
  /** There is no administrator yet. */
  setupNeeded: boolean;
  /** Making the first one needs the setup key, from where this is. */
  setupKeyNeeded: boolean;
}

export const getSession = (signal?: AbortSignal) => request<Session>('/api/session', { signal });

export const signIn = (userId: string, password: string) =>
  request<Session>('/api/session', { method: 'POST', body: JSON.stringify({ userId, password }) });

export const signOut = () => request<void>('/api/session', { method: 'DELETE' });

export const setUp = (body: { userId: string; name: string; password: string; setupKey: string }) =>
  request<Session>('/api/setup', { method: 'POST', body: JSON.stringify(body) });

export const changePassword = (current: string, password: string) =>
  request<void>('/api/session/password', { method: 'POST', body: JSON.stringify({ current, password }) });

// --- Administrators ---------------------------------------------------------------------------------------------------

export interface Admin {
  id: string;
  userId: string;
  name: string;
  createdAt: string;
  createdBy: string | null;
}

export const listAdmins = (signal?: AbortSignal) => request<Admin[]>('/api/admins', { signal });

export const addAdmin = (body: { userId: string; name: string; password: string }) =>
  request<Admin>('/api/admins', { method: 'POST', body: JSON.stringify(body) });

export const removeAdmin = (id: string) => request<void>(`/api/admins/${id}`, { method: 'DELETE' });

// --- Customer environments --------------------------------------------------------------------------------------------

export interface Environment {
  id: string;
  customer: string;
  name: string;
  url: string;
  /** Whether the App Builder is switched on there; unknown until it is read. */
  builder: boolean | null;
  lastSyncedAt: string | null;
  /** Why it couldn't be read the last time it was tried. */
  lastProblem: string | null;
  createdAt: string;
  createdBy: string;
  changes: number;
  accepted: number;
  summaries: number;
}

export interface Registration {
  customer: string;
  name: string;
  url: string;
  /** Its WMS_MARKETPLACE_KEY; when changing it, blank keeps the key it has. */
  key: string;
}

export type ChangeStatus = 'DRAFTING' | 'ACCEPTED' | 'IN_REVIEW' | 'RELEASED' | 'DISCARDED' | string;

export interface ChangeLine {
  id: string;
  number: string;
  title: string;
  status: ChangeStatus;
  requestedBy: string | null;
  createdAt: string | null;
  updatedAt: string | null;
  acceptedAt: string | null;
  acceptedBy: string | null;
  summaryState: 'WRITING' | 'READY' | 'FAILED' | null;
  hasSummary: boolean;
}

/** The final summary, as the environment's App Builder wrote it. */
export interface FinalSummary {
  overview: string;
  built: { area: string; what: string }[];
  implement: string[];
  test: { scenario: string; steps: string[]; expect: string }[];
  notes: string[];
}

export interface ChangeDetail {
  id: string;
  environmentId: string;
  customer: string;
  environment: string;
  number: string;
  title: string;
  status: ChangeStatus;
  requestedBy: string | null;
  createdAt: string | null;
  updatedAt: string | null;
  acceptedAt: string | null;
  acceptedBy: string | null;
  summary: {
    state: 'WRITING' | 'READY' | 'FAILED' | null;
    summary: Record<string, unknown> | null;
    by: string | null;
    at: string | null;
    problem: string | null;
  } | null;
  /** When the environment was last read. */
  syncedAt: string | null;
}

export const listEnvironments = (signal?: AbortSignal) => request<Environment[]>('/api/environments', { signal });

export const getEnvironment = (id: string, signal?: AbortSignal) => request<Environment>(`/api/environments/${id}`, { signal });

export const addEnvironment = (body: Registration) =>
  request<Environment>('/api/environments', { method: 'POST', body: JSON.stringify(body) });

export const changeEnvironment = (id: string, body: Registration) =>
  request<Environment>(`/api/environments/${id}`, { method: 'PUT', body: JSON.stringify(body) });

export const removeEnvironment = (id: string) => request<void>(`/api/environments/${id}`, { method: 'DELETE' });

export const syncEnvironment = (id: string) => request<Environment>(`/api/environments/${id}/sync`, { method: 'POST' });

export const listChanges = (id: string, signal?: AbortSignal) => request<ChangeLine[]>(`/api/environments/${id}/changes`, { signal });

export const getChange = (id: string, signal?: AbortSignal) => request<ChangeDetail>(`/api/changes/${id}`, { signal });

// --- Showing ----------------------------------------------------------------------------------------------------------

export const STATUS_LABEL: Record<string, string> = {
  DRAFTING: 'Drafting',
  ACCEPTED: 'Accepted',
  IN_REVIEW: 'In review',
  RELEASED: 'Released',
  DISCARDED: 'Discarded',
};

export function when(at: string | null): string {
  return at ? new Date(at).toLocaleString() : '—';
}

export function day(at: string | null): string {
  return at ? new Date(at).toLocaleDateString() : '—';
}

// --- Features ---------------------------------------------------------------------------------------------------------

export interface Grouping {
  /** Claude is set up, so change requests can be grouped. */
  available: boolean;
  running: boolean;
  /** Accepted change requests not grouped yet. */
  waiting: number;
  problem: string | null;
}

export interface FeatureCard {
  id: string;
  area: string;
  name: string;
  problem: string;
  environments: number;
  customers: number;
  changeRequests: number;
  averageCost: number | null;
  averageTokens: number | null;
  lastAccepted: string | null;
}

export interface Dashboard {
  grouping: Grouping;
  totals: { features: number; changeRequests: number; environments: number; customers: number; cost: number | null };
  areas: { area: string; features: FeatureCard[] }[];
}

export interface FeatureReport {
  id: string;
  area: string;
  name: string;
  problem: string;
  environments: number;
  customers: number;
  changeRequests: {
    id: string;
    number: string;
    title: string;
    environmentId: string;
    customer: string;
    environment: string;
    createdAt: string | null;
    acceptedAt: string | null;
    acceptedBy: string | null;
    inputTokens: number;
    outputTokens: number;
    cost: number | null;
    hasSummary: boolean;
  }[];
  requirements: { requirement: string; detail: string | null; from: { changeId: string; number: string; customer: string; environment: string }[] }[];
  parts: { area: string; what: string; number: string }[];
  size: {
    averageInputTokens: number;
    averageOutputTokens: number;
    averageCost: number | null;
    totalCost: number | null;
    smallestCost: number | null;
    largestCost: number | null;
    costKnownFor: number;
    averageDaysToAccept: number | null;
  };
  firstAccepted: string | null;
  lastAccepted: string | null;
}

export const getDashboard = (signal?: AbortSignal) => request<Dashboard>('/api/dashboard', { signal });

export const getFeature = (id: string, signal?: AbortSignal) => request<FeatureReport>(`/api/features/${id}`, { signal });

export const groupFeatures = () => request<Dashboard>('/api/features/group', { method: 'POST' });

export const regroupFeatures = () => request<Dashboard>('/api/features/regroup', { method: 'POST' });

export function money(value: number | null | undefined): string {
  if (value === null || value === undefined) return '—';
  return value.toLocaleString(undefined, { style: 'currency', currency: 'USD', maximumFractionDigits: value < 10 ? 2 : 0 });
}

export function tokens(value: number | null | undefined): string {
  if (value === null || value === undefined) return '—';
  if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}M`;
  if (value >= 1_000) return `${Math.round(value / 1_000)}k`;
  return String(value);
}

export function plural(n: number, one: string, many = `${one}s`): string {
  return `${n} ${n === 1 ? one : many}`;
}
