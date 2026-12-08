import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { AlertTriangle, Plus, Server } from 'lucide-react';
import { addEnvironment, errorMessage, listEnvironments, when, type Environment } from '../api';
import { EnvironmentForm } from './EnvironmentForm';

/** Every customer environment, by customer, with how many change requests and summaries each has. */
export function EnvironmentsPage() {
  const [environments, setEnvironments] = useState<Environment[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);

  const load = useCallback(
    (signal?: AbortSignal) =>
      listEnvironments(signal)
        .then((found) => {
          setEnvironments(found);
          setError(null);
        })
        .catch((e) => {
          if (!signal?.aborted) setError(errorMessage(e));
        }),
    [],
  );

  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal);
    return () => controller.abort();
  }, [load]);

  const customers = new Map<string, Environment[]>();
  (environments ?? []).forEach((e) => customers.set(e.customer, [...(customers.get(e.customer) ?? []), e]));

  return (
    <>
      <header className="page__head">
        <div>
          <h1>Customer environments</h1>
          <p className="muted">The change requests each customer built with the App Builder, and their final summaries.</p>
        </div>
        {!adding && (
          <button type="button" className="button button--primary" onClick={() => setAdding(true)}>
            <Plus size={16} aria-hidden="true" />
            Add environment
          </button>
        )}
      </header>

      {adding && (
        <EnvironmentForm
          onSave={async (registration) => {
            await addEnvironment(registration);
            setAdding(false);
            await load();
          }}
          onCancel={() => setAdding(false)}
        />
      )}

      {error && <p className="form__error">{error}</p>}
      {!environments && !error && <p className="muted">Loading…</p>}
      {environments?.length === 0 && !adding && (
        <div className="card empty">
          <Server size={28} aria-hidden="true" />
          <p>No customer environments yet.</p>
          <p className="muted">
            Add one with its address and the marketplace key set on it (WMS_MARKETPLACE_KEY), and its change requests appear here.
          </p>
        </div>
      )}

      {[...customers.entries()].map(([customer, list], index) => (
        <section key={customer} className="customer" aria-labelledby={`customer-${index}`}>
          <h2 id={`customer-${index}`}>{customer}</h2>
          <div className="environments">
            {list.map((environment) => (
              <Link key={environment.id} to={`/environments/${environment.id}`} className="card environment">
                <span className="environment__name">{environment.name}</span>
                <span className="muted environment__url">{environment.url}</span>
                <span className="environment__counts">
                  <span>
                    <strong>{environment.changes}</strong> change requests
                  </span>
                  <span>
                    <strong>{environment.accepted}</strong> accepted
                  </span>
                  <span>
                    <strong>{environment.summaries}</strong> summaries
                  </span>
                </span>
                {environment.lastProblem ? (
                  <span className="environment__problem">
                    <AlertTriangle size={14} aria-hidden="true" />
                    Couldn&apos;t be read
                  </span>
                ) : (
                  <span className="muted environment__read">
                    {environment.lastSyncedAt ? `Read ${when(environment.lastSyncedAt)}` : 'Not read yet'}
                  </span>
                )}
              </Link>
            ))}
          </div>
        </section>
      ))}
    </>
  );
}
