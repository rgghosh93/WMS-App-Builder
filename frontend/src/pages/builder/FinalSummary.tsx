import { useEffect, useId, useRef } from 'react';
import { FileText, RotateCcw, X } from 'lucide-react';
import type { FinalSummary, FinalSummaryStatus } from '../../api/builder';

const text = (value: unknown) => (typeof value === 'string' ? value : '');
const texts = (value: unknown) => (Array.isArray(value) ? value.map(text).filter((t) => t.trim() !== '') : []);
const objects = (value: unknown) =>
  Array.isArray(value) ? value.filter((v): v is Record<string, unknown> => typeof v === 'object' && v !== null) : [];

/** The summary as Claude wrote it, read carefully: it is whatever came back. */
export function readFinalSummary(written: Partial<FinalSummary> | Record<string, unknown>): FinalSummary {
  const input = written as Record<string, unknown>;
  return {
    overview: text(input.overview),
    built: objects(input.built).map((b) => ({ area: text(b.area), what: text(b.what) })),
    implement: texts(input.implement),
    test: objects(input.test).map((t) => ({ scenario: text(t.scenario), steps: texts(t.steps), expect: text(t.expect) })),
    notes: texts(input.notes),
  };
}

/**
 * The final summary of an accepted change request, as a page of its own: for the business, what was built, how to put
 * it to use and how to test it.
 */
export function FinalSummaryPage({
  status,
  title,
  number,
  onWrite,
  onClose,
}: {
  status: FinalSummaryStatus | null;
  title: string;
  number: string;
  /** Writes it, or writes it again. */
  onWrite: () => void;
  onClose: () => void;
}) {
  const titleId = useId();
  const panel = useRef<HTMLDivElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    panel.current?.querySelector<HTMLElement>('button')?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onCloseRef.current();
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      before?.focus?.();
    };
  }, []);

  const writing = status?.state === 'WRITING';
  const summary = status?.summary ? readFinalSummary(status.summary) : null;

  return (
    <div className="modal-layer">
      <div className="drawer-backdrop" onClick={onClose} aria-hidden="true" />
      <div className="modal modal--wide" role="dialog" aria-modal="true" aria-labelledby={titleId} ref={panel}>
        <header className="modal__header">
          <div>
            <p className="muted summary__number">{number} · Change request summary</p>
            <h2 id={titleId}>{title}</h2>
          </div>
          <button type="button" className="icon-button" aria-label="Close" onClick={onClose}>
            <X size={18} aria-hidden="true" />
          </button>
        </header>
        <div className="modal__body summary">
          {writing && (
            <p className="notice-info" role="status">
              {summary ? 'Writing it again' : 'Writing the summary'} from what was asked, the plan and what was built. This
              takes up to a minute.
            </p>
          )}
          {status?.state === 'FAILED' && status.problem && (
            <p className="form__error" role="alert">
              {status.problem}
            </p>
          )}
          {!status && <p className="muted">There is no summary yet.</p>}

          {summary && (
            <>
              <p className="summary__headline">{summary.overview}</p>

              <section aria-labelledby={`${titleId}-built`}>
                <h3 id={`${titleId}-built`}>What was built</h3>
                <div className="summary__changes">
                  {summary.built.map((part, i) => (
                    <div key={i} className="summary__change">
                      <p className="summary__area">{part.area}</p>
                      <p>{part.what}</p>
                    </div>
                  ))}
                </div>
              </section>

              {summary.implement.length > 0 && (
                <section aria-labelledby={`${titleId}-implement`}>
                  <h3 id={`${titleId}-implement`}>How to put it to use</h3>
                  <ol className="summary__steps">
                    {summary.implement.map((step, i) => (
                      <li key={i}>{step}</li>
                    ))}
                  </ol>
                </section>
              )}

              {summary.test.length > 0 && (
                <section aria-labelledby={`${titleId}-test`}>
                  <h3 id={`${titleId}-test`}>How to test it</h3>
                  <div className="summary__scenarios">
                    {summary.test.map((scenario, i) => (
                      <div key={i} className="summary__scenario">
                        <p className="summary__area">{scenario.scenario}</p>
                        <ol className="summary__steps">
                          {scenario.steps.map((step, j) => (
                            <li key={j}>{step}</li>
                          ))}
                        </ol>
                        <p>
                          <strong>Expected:</strong> {scenario.expect}
                        </p>
                      </div>
                    ))}
                  </div>
                </section>
              )}

              {(summary.notes ?? []).length > 0 && (
                <section aria-labelledby={`${titleId}-notes`}>
                  <h3 id={`${titleId}-notes`}>Good to know</h3>
                  <ul className="summary__out">
                    {summary.notes!.map((note, i) => (
                      <li key={i}>{note}</li>
                    ))}
                  </ul>
                </section>
              )}
            </>
          )}

          <footer className="modal__footer">
            <span className="muted">
              {summary && status?.at ? `Written for ${status.by ?? 'you'} on ${new Date(status.at).toLocaleString()}` : ''}
            </span>
            <span className="button-row">
              {!writing && (
                <button type="button" className="button" onClick={onWrite}>
                  {summary ? <RotateCcw size={16} aria-hidden="true" /> : <FileText size={16} aria-hidden="true" />}
                  {summary ? 'Write it again' : status?.state === 'FAILED' ? 'Try again' : 'Write the summary'}
                </button>
              )}
              <button type="button" className="button" onClick={onClose}>
                Close
              </button>
            </span>
          </footer>
        </div>
      </div>
    </div>
  );
}
