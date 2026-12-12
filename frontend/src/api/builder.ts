import { request } from './http';

export type ChangeStatus = 'DRAFTING' | 'ACCEPTED' | 'IN_REVIEW' | 'RELEASED' | 'DISCARDED';

export interface BuilderStatus {
  enabled: boolean;
  model: string;
  /** The agent may run the tests. */
  checks: boolean;
  /** Change requests can be tried in a preview here. */
  previews: boolean;
  /** The branch accepted changes go to. */
  acceptBranch: string;
}

/** A change request's own copy of the WMS, started to try it. */
export interface Preview {
  state: 'STARTING' | 'RUNNING' | 'FAILED';
  url: string | null;
  /** It shows the change as it is now. */
  upToDate: boolean;
  /** What it is doing while starting. */
  step: string | null;
  /** Why it failed. */
  problem: string | null;
  since: string;
  /** The administrator made for whoever started it, in its own throwaway database. */
  signIn: { userCode: string | null; password: string | null; note: string | null } | null;
  /** COPY: a copy of this WMS's data. DEMO: the demo warehouse, where the data can't be copied. */
  data: 'COPY' | 'DEMO' | null;
  /** When the data was copied. */
  copiedAt: string | null;
}

export interface TestDataStep {
  number: number;
  /** What it makes, in plain words. */
  says: string;
  /** For developers: how it is made, like "POST /api/orders". */
  request: string | null;
  outcome: 'WAITING' | 'DONE' | 'FAILED' | 'NOT_RUN' | null;
  /** Why it was refused, or for developers what came back. */
  result: string | null;
  /** Minutes it waits before it runs, to put time between things. */
  waitMinutes: number | null;
}

/** Making test data in the preview: the conversation about it, and the plan. */
export interface TestData {
  state: 'IDLE' | 'PLANNING' | 'PLANNED' | 'MAKING' | 'WAITING';
  notes: { from: 'PERSON' | 'AGENT'; text: string; at: string }[];
  /** `then`: what the next part does once this one is made; it is planned and shown for approval in turn. */
  plan: { summary: string; steps: TestDataStep[]; then: string | null } | null;
}

/** One side's regression tests: the server's or the screens'. */
export interface RegressionPart {
  passed: number;
  failed: number;
  /** For developers, the tests that failed; for everyone else, the parts of the WMS they cover. */
  failures: string[];
  /** For developers, the end of what the tests printed, when something failed. */
  output: string | null;
}

/** Every server and screen test, run on the change when someone asked, before accepting it. */
export interface Regression {
  state: 'RUNNING' | 'PASSED' | 'FAILED' | 'STOPPED';
  /** They ran on the change as it is now. */
  upToDate: boolean;
  startedBy: string;
  startedAt: string;
  finishedAt: string | null;
  server: RegressionPart | null;
  screens: RegressionPart | null;
}

/** A question the agent asks before building. */
export interface Question {
  question: string;
  /** Choices to pick from; none for a question answered in words. */
  options: { label: string; description: string | null }[];
  /** More than one choice can be picked. */
  multiple: boolean;
  /** The label of the choice the agent recommends. */
  recommended: string | null;
}

/** Questions the agent is waiting for answers to. */
export interface PendingQuestions {
  callId: string;
  intro: string | null;
  questions: Question[];
}

/** An answer to one question: the choices picked, and the person's own words. */
export interface Answer {
  question: number;
  chosen: string[];
  other: string | null;
}

export interface Accepted {
  at: string;
  by: string;
  into: string;
  /** Nothing has changed in it since. */
  upToDate: boolean;
}

/** A change someone asked the App Builder for. */
export interface ChangeSummary {
  id: string;
  number: string;
  title: string;
  status: ChangeStatus;
  /** The agent is working on it now. */
  working: boolean;
  requestedBy: string;
  createdAt: string;
  updatedAt: string;
  /** No plan is approved yet: the agent plans, and builds nothing until one is. */
  planning: boolean;
  /** The functional area of the WMS it is about, one of FUNCTIONAL_AREAS. */
  area: string;
}

/** The functional areas change requests are listed by, in the order a warehouse works. */
export const FUNCTIONAL_AREAS = [
  'Receiving',
  'Put-away',
  'Inventory',
  'Counting',
  'Replenishment',
  'Orders',
  'Picking',
  'Packing',
  'Shipping',
  'Master data',
  'Handhelds',
  'Dashboards and reports',
  'Users and security',
  'Other',
];

/** Where the change request's plan is. */
export interface PlanStatus {
  /** The agent's latest plan, its propose_plan call; none until it has proposed one. */
  latest: string | null;
  /** The plan that was approved; none if none was, or for change requests from before plans. */
  approvedId: string | null;
  approvedBy: string | null;
  approvedAt: string | null;
}

export type Block =
  | { type: 'text'; text: string }
  | { type: 'tool_call'; id: string; name: string; input: Record<string, unknown> }
  | { type: 'tool_result'; callId: string; content: string; error: boolean }
  /** A picture someone added, like a screenshot; fetched on its own from {@link imageUrl}. */
  | { type: 'image'; id: string; mediaType: string; name: string | null }
  /** A document someone attached, like a requirements document; downloaded from {@link documentUrl}. */
  | { type: 'document'; id: string; pdf: boolean; name: string | null; pages: number | null };

/** A document to attach to what you say, like a requirements document: a PDF, Word document or text file. */
export interface Attachment {
  name: string | null;
  /** The file, base64. */
  data: string;
}

/** Where a document attached to a change request is downloaded from. */
export function documentUrl(changeId: string, documentId: string): string {
  return `/api/builder/changes/${changeId}/documents/${documentId}`;
}

/** A picture to add to what you say, like a screenshot. */
export interface Picture {
  name: string | null;
  mediaType: string;
  /** The picture, base64. */
  data: string;
}

/** Where a picture added to a change request is shown from. */
export function imageUrl(changeId: string, imageId: string): string {
  return `/api/builder/changes/${changeId}/images/${imageId}`;
}

/** A turn of the conversation: what the person said, what the agent said and did, or what came of what it did. */
export interface Entry {
  seq: number;
  role: 'PERSON' | 'AGENT' | 'RESULTS';
  blocks: Block[];
  model: string | null;
  at: string;
}

export interface ChangeDetail {
  change: ChangeSummary;
  entries: Entry[];
  /** What the change touches so far: "M path" changed, "A path" added, "D path" deleted. */
  files: string[];
  branch: string;
  /** Why the agent's last run didn't finish, if it didn't. */
  lastProblem: string | null;
  inputTokens: number;
  outputTokens: number;
  accepted: Accepted | null;
  preview: Preview | null;
  /** Questions the agent is waiting for answers to. */
  questions: PendingQuestions | null;
  /** Set when it is closed. */
  discarded: { at: string; by: string; reason: string | null } | null;
  /**
   * The person may see how it is built. Without it, the server leaves out code, files, test output, branch and model use,
   * and the conversation is in business terms only.
   */
  developer: boolean;
  /** Making test data in the running preview; none without a preview. */
  testData: TestData | null;
  /** The regression tests, once someone has asked for them. */
  regression: Regression | null;
  plan: PlanStatus;
  /** The final summary of an accepted change request, once someone asks for it. */
  summary: FinalSummaryStatus | null;
}

/** The final summary: what was built, how to put it to use and how to test it, in business terms. */
export interface FinalSummary {
  overview: string;
  built: { area: string; what: string }[];
  implement: string[];
  test: { scenario: string; steps: string[]; expect: string }[];
  notes?: string[];
}

export interface FinalSummaryStatus {
  state: 'WRITING' | 'READY' | 'FAILED';
  /** The summary last written; it stays while a new one is written, and if writing it again fails. */
  summary: Partial<FinalSummary> | null;
  /** Who asked for it to be written. */
  by: string | null;
  at: string | null;
  /** Why it couldn't be written, the last time it was tried. */
  problem: string | null;
}

/** Something a change request you asked for needs from you. */
export interface BuilderNotification {
  id: string;
  number: string;
  title: string;
  kind: 'FINISHED' | 'QUESTIONS' | 'PLAN_READY' | 'PROBLEM' | 'TESTS_PASSED' | 'TESTS_FAILED';
  message: string;
  at: string;
}

export function builderNotifications(signal?: AbortSignal): Promise<BuilderNotification[]> {
  return request('/api/builder/notifications', { signal });
}

/** You have looked at it; it no longer needs you. */
export function markSeen(id: string): Promise<void> {
  return request(`/api/builder/changes/${id}/seen`, { method: 'POST' });
}

export function builderStatus(signal?: AbortSignal): Promise<BuilderStatus> {
  return request('/api/builder/status', { signal });
}

export function listChanges(signal?: AbortSignal): Promise<ChangeSummary[]> {
  return request('/api/builder/changes', { signal });
}

export function getChange(id: string, signal?: AbortSignal): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}`, { signal });
}

/** What is said, with any pictures and documents. */
const said = (text: string, pictures: Picture[], documents: Attachment[]) =>
  JSON.stringify({
    text,
    ...(pictures.length > 0 && { images: pictures.map(({ name, mediaType, data }) => ({ name, mediaType, data })) }),
    ...(documents.length > 0 && { documents: documents.map(({ name, data }) => ({ name, data })) }),
  });

export function startChange(text: string, pictures: Picture[] = [], documents: Attachment[] = []): Promise<ChangeDetail> {
  return request('/api/builder/changes', { method: 'POST', body: said(text, pictures, documents) });
}

export function sayToAgent(id: string, text: string, pictures: Picture[] = [], documents: Attachment[] = []): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/messages`, { method: 'POST', body: said(text, pictures, documents) });
}

export function stopAgent(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/stop`, { method: 'POST' });
}

export function answerQuestions(id: string, callId: string, answers: Answer[]): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/answers`, { method: 'POST', body: JSON.stringify({ callId, answers }) });
}

/** Approves the agent's latest plan, {@code callId}; it builds it. */
export function approvePlan(id: string, callId: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/plan/approve`, { method: 'POST', body: JSON.stringify({ callId }) });
}

export function discardChange(id: string, reason: string | null): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/discard`, { method: 'POST', body: JSON.stringify({ reason }) });
}

export function reopenChange(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/reopen`, { method: 'POST' });
}

/** Runs every server and screen test on the change, in the background; whoever asked for it is told when they finish. */
export function startRegression(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/regression`, { method: 'POST' });
}

/** Writes the final summary of an accepted change request, or writes it again, in the background. */
export function writeSummary(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/summary`, { method: 'POST' });
}

export function acceptChange(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/accept`, { method: 'POST' });
}

/** @param keepData start again on the data the preview has, test data included, rather than a fresh copy */
export function startPreview(id: string, keepData = false): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/preview${keepData ? '?keepData=true' : ''}`, { method: 'POST' });
}

export function stopPreview(id: string): Promise<ChangeDetail> {
  return request(`/api/builder/changes/${id}/preview`, { method: 'DELETE' });
}
