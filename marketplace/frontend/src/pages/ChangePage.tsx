import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { ArrowLeft } from 'lucide-react';
import { errorMessage, getChange, STATUS_LABEL, when, type ChangeDetail } from '../api';
import { readSummary, Summary } from '../Summary';

/** A change request and its final summary, as the customer environment wrote it. */
export function ChangePage() {
  const { id = '' } = useParams();
  const [change, setChange] = useState<ChangeDetail | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    getChange(id, controller.signal)
      .then(setChange)
      .catch((e) => {
        if (!controller.signal.aborted) setError(errorMessage(e));
      });
    return () => controller.abort();
  }, [id]);

  if (error) return <p className="form__error">{error}</p>;
  if (!change) return <p className="muted">Loading…</p>;

  const summary = change.summary?.summary ? readSummary(change.summary.summary) : null;
  return (
    <>
      <Link to={`/environments/${change.environmentId}`} className="back">
        <ArrowLeft size={16} aria-hidden="true" />
        {change.customer} · {change.environment}
      </Link>
      <header className="page__head">
        <div>
          <p className="muted">
            {change.number} · Change request summary
          </p>
          <h1>{change.title}</h1>
          <p className="muted">
            <span className={`status status--${change.status.toLowerCase()}`}>{STATUS_LABEL[change.status] ?? change.status}</span>{' '}
            · asked by {change.requestedBy ?? '—'} on {when(change.createdAt)}
            {change.acceptedAt && ` · accepted by ${change.acceptedBy} on ${when(change.acceptedAt)}`}
          </p>
        </div>
      </header>

      {summary ? (
        <article className="card">
          <Summary summary={summary} />
          <p className="muted summary__written">
            Written for {change.summary?.by ?? 'them'} on {when(change.summary?.at ?? null)} · read from the environment{' '}
            {when(change.syncedAt)}
          </p>
        </article>
      ) : (
        <p className="card empty muted">
          {change.summary?.state === 'WRITING'
            ? 'Its summary is being written in the environment. It shows here once the environment is read again.'
            : change.acceptedAt
            ? "No final summary has been written for it yet. Someone in the customer's environment writes it with Change request summary."
            : 'It has no final summary: it is written once the change request is accepted.'}
        </p>
      )}
    </>
  );
}
