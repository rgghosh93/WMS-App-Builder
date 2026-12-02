import { useState } from 'react';
import { ArrowRight, CheckCircle2, CircleDashed, Clock, Database, Loader2, Sparkles, XCircle } from 'lucide-react';
import type { TestData, TestDataStep } from '../../api/builder';

/**
 * Make test data: describe the data you want in the preview in your own words, check the plan, and it is made, in the
 * preview only. Its data is a copy that is deleted with the preview; nothing made here reaches the WMS itself.
 */
export function TestDataPanel({
  testData,
  developer,
  onAsk,
  onApprove,
  onDiscard,
}: {
  testData: TestData;
  developer: boolean;
  onAsk: (text: string) => Promise<boolean>;
  onApprove: () => void;
  onDiscard: () => void;
}) {
  const [text, setText] = useState('');
  const [sending, setSending] = useState(false);
  const busy = testData.state === 'PLANNING' || testData.state === 'MAKING';

  const send = async () => {
    if (!text.trim() || busy || sending) return;
    setSending(true);
    if (await onAsk(text.trim())) setText('');
    setSending(false);
  };

  return (
    <section className="test-data" aria-label="Make test data">
      <header className="test-data__head">
        <Database size={16} aria-hidden="true" />
        <h3>Make test data</h3>
        <span className="muted">Only in this preview. It's deleted with the preview and never reaches the WMS.</span>
      </header>

      {testData.notes.length > 0 && (
        <ol className="test-data__notes" aria-label="Test data conversation">
          {testData.notes.map((note, i) => (
            <li key={i} className={note.from === 'PERSON' ? 'test-data__note test-data__note--person' : 'test-data__note'}>
              {note.text}
            </li>
          ))}
        </ol>
      )}

      {testData.state === 'PLANNING' && (
        <p className="muted test-data__busy" role="status">
          <Loader2 size={14} aria-hidden="true" className="spin" /> Working out what to make…
        </p>
      )}

      {testData.plan && (testData.state === 'PLANNED' || testData.state === 'MAKING' || testData.plan.steps.some((s) => s.outcome)) && (
        <div className="test-data__plan" aria-label="Test data plan">
          <p className="test-data__summary">
            <Sparkles size={14} aria-hidden="true" /> {testData.plan.summary}
          </p>
          <ol className="test-data__steps">
            {testData.plan.steps.map((step) => (
              <PlanStep key={step.number} step={step} developer={developer} />
            ))}
          </ol>
          {testData.plan.then && (
            <p className="test-data__then">
              <ArrowRight size={14} aria-hidden="true" /> Then: {testData.plan.then} You'll see that plan before it's made.
            </p>
          )}
          {testData.state === 'PLANNED' && (
            <div className="button-row">
              <button type="button" className="button button--primary" onClick={onApprove}>
                Make this data
              </button>
              <button type="button" className="button" onClick={onDiscard}>
                Not this
              </button>
            </div>
          )}
          {testData.state === 'MAKING' && (
            <p className="muted test-data__busy" role="status">
              <Loader2 size={14} aria-hidden="true" className="spin" /> Making it…
            </p>
          )}
        </div>
      )}

      <form
        className="composer"
        onSubmit={(e) => {
          e.preventDefault();
          void send();
        }}
      >
        <textarea
          aria-label="Describe the test data"
          rows={2}
          disabled={busy}
          placeholder={
            testData.state === 'PLANNED'
              ? 'Or say what to change in the plan'
              : 'Describe the data you want, like "5 orders for Acme due today, 3 of them picked, packed and shipped"'
          }
          value={text}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
              e.preventDefault();
              void send();
            }
          }}
        />
        <div className="composer__bar">
          <span className="muted">You'll see the plan before anything is made.</span>
          <button type="submit" className="button" disabled={busy || sending || !text.trim()}>
            {sending ? 'Sending…' : 'Plan it'}
          </button>
        </div>
      </form>
    </section>
  );
}

function PlanStep({ step, developer }: { step: TestDataStep; developer: boolean }) {
  const Icon = step.outcome === 'DONE' ? CheckCircle2 : step.outcome === 'FAILED' ? XCircle : step.outcome === 'WAITING' ? Loader2 : CircleDashed;
  return (
    <li className={`test-data__step${step.outcome ? ` test-data__step--${step.outcome.toLowerCase()}` : ''}`}>
      <div className="test-data__step-row">
        {step.outcome && <Icon size={14} aria-hidden="true" className={step.outcome === 'WAITING' ? 'spin' : undefined} />}
        <span className="test-data__step-text">
          <span>{step.says}</span>
          {step.waitMinutes ? (
            <span className="muted test-data__wait">
              <Clock size={12} aria-hidden="true" /> {step.outcome === 'WAITING' ? 'Waiting' : 'Waits'} {step.waitMinutes} minute
              {step.waitMinutes === 1 ? '' : 's'} first
            </span>
          ) : null}
          {step.outcome === 'FAILED' && step.result && <span className="test-data__why">Refused: {step.result.replace(/^HTTP \d+: /, '')}</span>}
          {step.outcome === 'NOT_RUN' && <span className="muted">Not made</span>}
          {developer && step.request && <code className="test-data__request">{step.request}</code>}
        </span>
      </div>
    </li>
  );
}
