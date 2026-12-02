import { request } from './http';
import type { TestData } from './builder';

/** What this WMS is, when it is an App Builder preview. */
export interface PreviewStatus {
  preview: boolean;
  /** Test data can be made from these screens, by the person signed in. */
  testData: boolean;
  /** They may see how each step of it is made. */
  developer: boolean;
}

/** The status, or null where this isn't a preview: everywhere the WMS really runs. */
export async function previewStatus(signal?: AbortSignal): Promise<PreviewStatus | null> {
  try {
    return await request<PreviewStatus>('/api/preview', { signal });
  } catch {
    return null;
  }
}

export function previewTestData(signal?: AbortSignal): Promise<TestData> {
  return request('/api/preview/test-data', { signal });
}

export function askPreviewTestData(text: string): Promise<TestData> {
  return request('/api/preview/test-data', { method: 'POST', body: JSON.stringify({ text }) });
}

export function approvePreviewTestData(): Promise<TestData> {
  return request('/api/preview/test-data/approve', { method: 'POST' });
}

export function discardPreviewTestData(): Promise<TestData> {
  return request('/api/preview/test-data/discard', { method: 'POST' });
}
