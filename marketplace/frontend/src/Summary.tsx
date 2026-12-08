import type { FinalSummary } from './api';

const text = (value: unknown) => (typeof value === 'string' ? value : '');
const texts = (value: unknown) => (Array.isArray(value) ? value.map(text).filter((t) => t.trim() !== '') : []);
const objects = (value: unknown) =>
  Array.isArray(value) ? value.filter((v): v is Record<string, unknown> => typeof v === 'object' && v !== null) : [];

/** The summary as the environment sent it, read carefully: it is whatever came. */
export function readSummary(input: Record<string, unknown>): FinalSummary {
  return {
    overview: text(input.overview),
    built: objects(input.built).map((b) => ({ area: text(b.area), what: text(b.what) })),
    implement: texts(input.implement),
    test: objects(input.test).map((t) => ({ scenario: text(t.scenario), steps: texts(t.steps), expect: text(t.expect) })),
    notes: texts(input.notes),
  };
}

/** A change request's final summary: what was built, how to put it to use and how to test it. */
export function Summary({ summary }: { summary: FinalSummary }) {
  return (
    <div className="summary">
      <p className="summary__overview">{summary.overview}</p>

      <section aria-labelledby="summary-built">
        <h2 id="summary-built">What was built</h2>
        <div className="summary__cards">
          {summary.built.map((part, i) => (
            <div key={i} className="card card--muted">
              <p className="summary__area">{part.area}</p>
              <p>{part.what}</p>
            </div>
          ))}
        </div>
      </section>

      {summary.implement.length > 0 && (
        <section aria-labelledby="summary-implement">
          <h2 id="summary-implement">How to put it to use</h2>
          <ol className="summary__steps">
            {summary.implement.map((step, i) => (
              <li key={i}>{step}</li>
            ))}
          </ol>
        </section>
      )}

      {summary.test.length > 0 && (
        <section aria-labelledby="summary-test">
          <h2 id="summary-test">How to test it</h2>
          <div className="summary__scenarios">
            {summary.test.map((scenario, i) => (
              <div key={i} className="card card--muted">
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

      {summary.notes.length > 0 && (
        <section aria-labelledby="summary-notes">
          <h2 id="summary-notes">Good to know</h2>
          <ul className="summary__steps">
            {summary.notes.map((note, i) => (
              <li key={i}>{note}</li>
            ))}
          </ul>
        </section>
      )}
    </div>
  );
}
