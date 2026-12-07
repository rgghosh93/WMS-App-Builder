import { useEffect, useId, useRef, useState } from 'react';
import { CheckCircle2, FileText, Hammer, ListChecks, X } from 'lucide-react';

/** The agent's plan for a change, proposed before it builds anything. */
export interface ChangePlan {
  summary: string;
  /** Each with where it comes from in a document the person attached, if it does. */
  requirements: { requirement: string; detail: string | null; source: string | null }[];
  changes: { area: string; what: string }[];
  acceptance: string[];
  assumptions: string[];
  outOfScope: string[];
  /** For developers: how it will be built. The server leaves it out for everyone else. */
  technicalNotes: string | null;
}

const text = (value: unknown) => (typeof value === 'string' ? value : '');
const texts = (value: unknown) => (Array.isArray(value) ? value.map(text).filter((t) => t.trim() !== '') : []);
const objects = (value: unknown) =>
  Array.isArray(value) ? value.filter((v): v is Record<string, unknown> => typeof v === 'object' && v !== null) : [];

/** The plan in a propose_plan call, read carefully: it is whatever the agent sent. */
export function readPlan(input: Record<string, unknown>): ChangePlan {
  return {
    summary: text(input.summary),
    requirements: objects(input.requirements)
      .map((r) => ({ requirement: text(r.requirement), detail: text(r.detail) || null, source: text(r.source) || null }))
      .filter((r) => r.requirement.trim() !== ''),
    changes: objects(input.changes).map((c) => ({ area: text(c.area), what: text(c.what) })),
    acceptance: texts(input.acceptance),
    assumptions: texts(input.assumptions),
    outOfScope: texts(input.out_of_scope),
    technicalNotes: text(input.technical_notes) || null,
  };
}

/**
 * Where a plan stands: the one to approve, the one that was approved, or one a later plan replaced.
 */
export type PlanState = 'current' | 'approved' | 'replaced';

interface PlanProps {
  plan: ChangePlan;
  state: PlanState;
  title: string;
  number: string;
  /** Shows the developers' notes on how it will be built. */
  technical: boolean;
  /** Approves it; none when it can't be approved now. */
  onApprove: (() => Promise<void>) | null;
}

const STATE: Record<PlanState, string> = {
  current: 'Plan for your approval',
  approved: 'Approved plan',
  replaced: 'Earlier plan, replaced by a newer one',
};

/** The plan in the conversation: its summary and size, opening the full plan, and approving it. */
export function PlanCard({ plan, state, title, number, technical, onApprove }: PlanProps) {
  const [open, setOpen] = useState(false);
  return (
    <div className={`plan-card plan-card--${state}`} aria-label={STATE[state]} role="group">
      <p className="plan-card__head">
        {state === 'approved' ? <CheckCircle2 size={18} aria-hidden="true" /> : <ListChecks size={18} aria-hidden="true" />}
        {STATE[state]}
      </p>
      {state !== 'replaced' && <p>{plan.summary}</p>}
      <p className="muted plan-card__facts">
        {plan.requirements.length} {plan.requirements.length === 1 ? 'requirement' : 'requirements'} · {plan.changes.length}{' '}
        {plan.changes.length === 1 ? 'part' : 'parts'} of the WMS
      </p>
      <div className="button-row">
        <button type="button" className={state === 'current' ? 'button' : 'button button--quiet'} onClick={() => setOpen(true)}>
          <FileText size={16} aria-hidden="true" />
          Open plan
        </button>
        {state === 'current' && onApprove && <ApproveButton onApprove={onApprove} />}
      </div>
      {open && (
        <PlanPage
          plan={plan}
          state={state}
          title={title}
          number={number}
          technical={technical}
          onApprove={onApprove}
          onClose={() => setOpen(false)}
        />
      )}
    </div>
  );
}

function ApproveButton({ onApprove, after }: { onApprove: () => Promise<void>; after?: () => void }) {
  const [approving, setApproving] = useState(false);
  return (
    <button
      type="button"
      className="button button--primary"
      disabled={approving}
      onClick={async () => {
        setApproving(true);
        try {
          await onApprove();
          after?.();
        } finally {
          setApproving(false);
        }
      }}
    >
      <Hammer size={16} aria-hidden="true" />
      {approving ? 'Approving…' : 'Approve plan and build'}
    </button>
  );
}

/** The plan as a page of its own, to read before approving it. */
function PlanPage({ plan, state, title, number, technical, onApprove, onClose }: PlanProps & { onClose: () => void }) {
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

  return (
    <div className="modal-layer">
      <div className="drawer-backdrop" onClick={onClose} aria-hidden="true" />
      <div className="modal modal--wide" role="dialog" aria-modal="true" aria-labelledby={titleId} ref={panel}>
        <header className="modal__header">
          <div>
            <p className="muted summary__number">
              {number} · {STATE[state]}
            </p>
            <h2 id={titleId}>{title}</h2>
          </div>
          <button type="button" className="icon-button" aria-label="Close" onClick={onClose}>
            <X size={18} aria-hidden="true" />
          </button>
        </header>
        <div className="modal__body summary">
          <p className="summary__headline">{plan.summary}</p>

          <section aria-labelledby={`${titleId}-req`}>
            <h3 id={`${titleId}-req`}>Functional requirements</h3>
            <ol className="plan__requirements">
              {plan.requirements.map((r, i) => (
                <li key={i}>
                  <span className="plan__fr">FR-{i + 1}</span>
                  <span className="summary__check">
                    <span>{r.requirement}</span>
                    {r.detail && <span className="muted">{r.detail}</span>}
                    {r.source && <span className="plan__source">From the document: {r.source}</span>}
                  </span>
                </li>
              ))}
            </ol>
          </section>

          <section aria-labelledby={`${titleId}-where`}>
            <h3 id={`${titleId}-where`}>Where it changes</h3>
            <div className="summary__changes">
              {plan.changes.map((change, i) => (
                <div key={i} className="summary__change">
                  <p className="summary__area">{change.area}</p>
                  <p>{change.what}</p>
                </div>
              ))}
            </div>
          </section>

          {plan.acceptance.length > 0 && (
            <section aria-labelledby={`${titleId}-done`}>
              <h3 id={`${titleId}-done`}>How you'll know it works</h3>
              <ul className="summary__out">
                {plan.acceptance.map((check, i) => (
                  <li key={i}>{check}</li>
                ))}
              </ul>
            </section>
          )}

          {plan.assumptions.length > 0 && (
            <section aria-labelledby={`${titleId}-assumed`}>
              <h3 id={`${titleId}-assumed`}>Assumptions</h3>
              <ul className="summary__out">
                {plan.assumptions.map((thing, i) => (
                  <li key={i}>{thing}</li>
                ))}
              </ul>
            </section>
          )}

          {plan.outOfScope.length > 0 && (
            <section aria-labelledby={`${titleId}-out`}>
              <h3 id={`${titleId}-out`}>Not included</h3>
              <ul className="summary__out">
                {plan.outOfScope.map((thing, i) => (
                  <li key={i}>{thing}</li>
                ))}
              </ul>
            </section>
          )}

          {technical && plan.technicalNotes && (
            <section aria-labelledby={`${titleId}-tech`}>
              <h3 id={`${titleId}-tech`}>Technical notes</h3>
              <p className="plan__technical">{plan.technicalNotes}</p>
            </section>
          )}

          <footer className="modal__footer">
            <span className="muted">
              {state === 'current' ? 'To change it, close this and tell the agent what to change or add.' : ''}
            </span>
            <div className="button-row">
              <button type="button" className="button" onClick={onClose}>
                Close
              </button>
              {state === 'current' && onApprove && <ApproveButton onApprove={onApprove} after={onClose} />}
            </div>
          </footer>
        </div>
      </div>
    </div>
  );
}
