import { useCallback, useEffect, useRef, useState } from 'react';
import { Database, RefreshCw, X } from 'lucide-react';
import type { TestData } from '../../api/builder';
import { errorMessage } from '../../api/http';
import {
  approvePreviewTestData,
  askPreviewTestData,
  discardPreviewTestData,
  previewStatus,
  previewTestData,
  type PreviewStatus,
} from '../../api/preview';
import { TestDataPanel } from './TestDataPanel';

const OPEN = 'wms.preview.testData.open';

function remembered(): boolean {
  try {
    return window.sessionStorage.getItem(OPEN) === '1';
  } catch {
    return false;
  }
}

function remember(open: boolean) {
  try {
    if (open) window.sessionStorage.setItem(OPEN, '1');
    else window.sessionStorage.removeItem(OPEN);
  } catch {
    // Only a convenience: the panel starts closed.
  }
}

/**
 * Make test data, inside an App Builder preview: a panel beside the preview's own screens, so you see the data arrive
 * while you describe it. Only in a preview; everywhere else this shows nothing.
 */
export function PreviewTestDataDock() {
  const [status, setStatus] = useState<PreviewStatus | null>(null);
  const [open, setOpen] = useState(remembered);
  const [testData, setTestData] = useState<TestData | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [made, setMade] = useState(false);
  const last = useRef<TestData['state'] | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    void previewStatus(controller.signal).then((s) => {
      if (!controller.signal.aborted) setStatus(s);
    });
    return () => controller.abort();
  }, []);

  const show = useCallback((next: TestData) => {
    // Something was just made: the screens behind show it once they load again.
    if (last.current === 'MAKING' && next.state !== 'MAKING') setMade(true);
    last.current = next.state;
    setTestData(next);
  }, []);

  const load = useCallback(async () => {
    try {
      show(await previewTestData());
      setProblem(null);
    } catch (e) {
      setProblem(errorMessage(e));
    }
  }, [show]);

  const usable = status?.testData === true;
  useEffect(() => {
    if (usable && open) void load();
  }, [usable, open, load]);

  const busy = testData?.state === 'PLANNING' || testData?.state === 'MAKING';
  useEffect(() => {
    if (!usable || !open || !busy) return;
    const timer = window.setInterval(() => void load(), 1500);
    return () => window.clearInterval(timer);
  }, [usable, open, busy, load]);

  if (!usable) return null;

  const toggle = (next: boolean) => {
    setOpen(next);
    remember(next);
  };

  const act = async (call: () => Promise<TestData>): Promise<boolean> => {
    try {
      show(await call());
      setProblem(null);
      return true;
    } catch (e) {
      setProblem(errorMessage(e));
      return false;
    }
  };

  if (!open) {
    return (
      <button type="button" className="button button--primary test-data-dock__open" onClick={() => toggle(true)}>
        <Database size={16} aria-hidden="true" /> Make test data
      </button>
    );
  }

  return (
    <aside className="test-data-dock" aria-label="Test data for this preview">
      <button type="button" className="icon-button test-data-dock__close" aria-label="Close test data" onClick={() => toggle(false)}>
        <X size={18} aria-hidden="true" />
      </button>
      {problem && (
        <p className="notice" role="alert">
          {problem}
        </p>
      )}
      {made && (
        <div className="test-data-dock__made">
          <span>Made. Load the screen again to see it.</span>
          <button type="button" className="button" onClick={() => window.location.reload()}>
            <RefreshCw size={14} aria-hidden="true" /> Refresh
          </button>
        </div>
      )}
      {testData ? (
        <TestDataPanel
          testData={testData}
          developer={status.developer}
          onAsk={(text) => {
            setMade(false);
            return act(() => askPreviewTestData(text));
          }}
          onApprove={() => {
            // From here on, whatever it settles on is what was made.
            last.current = 'MAKING';
            void act(approvePreviewTestData);
          }}
          onDiscard={() => void act(discardPreviewTestData)}
        />
      ) : (
        !problem && <p className="muted">Loading…</p>
      )}
    </aside>
  );
}
