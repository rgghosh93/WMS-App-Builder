import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { ArrowLeft } from 'lucide-react';
import { day, errorMessage, getFeature, money, plural, tokens, type FeatureReport } from '../api';
import { Tile } from './DashboardPage';

/** One feature: who built it, what it does, and what it takes to build. */
export function FeaturePage() {
  const { id = '' } = useParams();
  const [feature, setFeature] = useState<FeatureReport | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    getFeature(id, controller.signal)
      .then(setFeature)
      .catch((e) => {
        if (!controller.signal.aborted) setError(errorMessage(e));
      });
    return () => controller.abort();
  }, [id]);

  if (error) return <p className="form__error">{error}</p>;
  if (!feature) return <p className="muted">Loading…</p>;

  const size = feature.size;
  const parts = new Map<string, { what: string; number: string }[]>();
  feature.parts.forEach((p) => parts.set(p.area, [...(parts.get(p.area) ?? []), { what: p.what, number: p.number }]));

  return (
    <>
      <Link to="/" className="back">
        <ArrowLeft size={16} aria-hidden="true" />
        Features
      </Link>
      <header className="page__head">
        <div>
          <p className="muted">{feature.area} · Feature report</p>
          <h1>{feature.name}</h1>
          <p className="feature__lead">{feature.problem}</p>
        </div>
      </header>

      <div className="tiles" aria-label="Feature facts">
        <Tile label="Environments that built it" value={String(feature.environments)} note={plural(feature.customers, 'customer')} />
        <Tile label="Change requests" value={String(feature.changeRequests.length)} />
        <Tile
          label="Average cost to build"
          value={money(size.averageCost)}
          note={size.costKnownFor < feature.changeRequests.length ? `from ${size.costKnownFor} with a known price` : undefined}
        />
        <Tile
          label="Average tokens"
          value={tokens(size.averageInputTokens + size.averageOutputTokens)}
          note={`${tokens(size.averageInputTokens)} in · ${tokens(size.averageOutputTokens)} out`}
        />
        <Tile
          label="Days from asked to accepted"
          value={size.averageDaysToAccept === null ? '—' : size.averageDaysToAccept.toFixed(1)}
          note="on average"
        />
      </div>

      <section className="card report" aria-labelledby="report-requirements">
        <h2 id="report-requirements">Functional requirements covered</h2>
        {feature.requirements.length === 0 ? (
          <p className="muted">Its change requests have no approved plans with requirements.</p>
        ) : (
          <table className="table table--plain" aria-label="Functional requirements">
            <thead>
              <tr>
                <th scope="col">Requirement</th>
                <th scope="col">Covered by</th>
              </tr>
            </thead>
            <tbody>
              {feature.requirements.map((r, i) => (
                <tr key={i}>
                  <td>
                    {r.requirement}
                    {r.detail && <span className="muted requirement__detail">{r.detail}</span>}
                  </td>
                  <td>
                    <span className="sources">
                      {r.from.map((s) => (
                        <Link key={s.changeId} to={`/changes/${s.changeId}`} className="badge" title={`${s.customer} · ${s.environment}`}>
                          {s.customer} {s.number}
                        </Link>
                      ))}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>

      {parts.size > 0 && (
        <section className="card report" aria-labelledby="report-parts">
          <h2 id="report-parts">Where it changes the WMS</h2>
          <div className="summary__cards">
            {[...parts.entries()].map(([area, list]) => (
              <div key={area} className="card card--muted">
                <p className="summary__area">{area}</p>
                <ul className="summary__steps">
                  {list.map((p, i) => (
                    <li key={i}>
                      {p.what} <span className="muted">({p.number})</span>
                    </li>
                  ))}
                </ul>
              </div>
            ))}
          </div>
        </section>
      )}

      <section className="card report" aria-labelledby="report-changes">
        <h2 id="report-changes">Change requests</h2>
        <table className="table table--plain" aria-label="Change requests in this feature">
          <thead>
            <tr>
              <th scope="col">Customer</th>
              <th scope="col">Change request</th>
              <th scope="col">Accepted</th>
              <th scope="col" className="right">
                Tokens
              </th>
              <th scope="col" className="right">
                Cost
              </th>
            </tr>
          </thead>
          <tbody>
            {feature.changeRequests.map((c) => (
              <tr key={c.id}>
                <td>
                  {c.customer}
                  <span className="muted requirement__detail">{c.environment}</span>
                </td>
                <td>
                  <Link to={`/changes/${c.id}`} className="link">
                    {c.number} {c.title}
                  </Link>
                </td>
                <td className="nowrap">{day(c.acceptedAt)}</td>
                <td className="right nowrap">{tokens(c.inputTokens + c.outputTokens)}</td>
                <td className="right nowrap">{money(c.cost)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <p className="muted report__note">
          Cost is estimated at Claude&apos;s list prices with every input token at the full price; much of it is read from the
          cache, which costs less, so the real cost is lower. Smallest {money(size.smallestCost)}, largest {money(size.largestCost)},
          {' '}
          {money(size.totalCost)} in all.
        </p>
      </section>
    </>
  );
}
