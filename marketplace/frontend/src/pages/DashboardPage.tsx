import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { AlertTriangle, Layers, RefreshCw, Sparkles } from 'lucide-react';
import { errorMessage, getDashboard, groupFeatures, money, plural, regroupFeatures, tokens, type Dashboard } from '../api';

const POLL_MS = 2000;

/** The features customers built with the App Builder, by area of the WMS, grouped by the problem they solve. */
export function DashboardPage() {
  const [dashboard, setDashboard] = useState<Dashboard | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);

  const load = useCallback(
    (signal?: AbortSignal) =>
      getDashboard(signal)
        .then((found) => {
          setDashboard(found);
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

  const grouping = dashboard?.grouping;
  const busy = grouping?.running ?? false;
  useEffect(() => {
    if (!busy) return;
    const handle = setInterval(() => load(), POLL_MS);
    return () => clearInterval(handle);
  }, [busy, load]);

  const act = async (action: () => Promise<Dashboard>) => {
    setError(null);
    setConfirming(false);
    try {
      setDashboard(await action());
    } catch (e) {
      setError(errorMessage(e));
    }
  };

  if (error && !dashboard) return <p className="form__error">{error}</p>;
  if (!dashboard || !grouping) return <p className="muted">Loading…</p>;

  const most = Math.max(1, ...dashboard.areas.flatMap((a) => a.features.map((f) => f.environments)));

  return (
    <>
      <header className="page__head">
        <div>
          <h1>Features</h1>
          <p className="muted">
            What customers built with the App Builder, across every environment: grouped by the problem each change solves, by
            area of the WMS.
          </p>
        </div>
        {grouping.available && (
          <div className="button-row">
            {grouping.waiting > 0 && !busy && (
              <button type="button" className="button" onClick={() => act(groupFeatures)}>
                <Sparkles size={16} aria-hidden="true" />
                Group new ones
              </button>
            )}
            <button type="button" className="button" onClick={() => setConfirming(true)} disabled={busy}>
              <RefreshCw size={16} aria-hidden="true" />
              Group all again
            </button>
          </div>
        )}
      </header>

      {confirming && (
        <div className="card confirm" role="group" aria-label="Confirm grouping again">
          <p>
            Claude groups every accepted change request again from the start, one at a time: features may be named and split
            differently. It uses Claude for each change request ({plural(dashboard.totals.changeRequests, 'call')}).
          </p>
          <div className="button-row">
            <button type="button" className="button button--primary" onClick={() => act(regroupFeatures)}>
              Group all again
            </button>
            <button type="button" className="button" onClick={() => setConfirming(false)}>
              Cancel
            </button>
          </div>
        </div>
      )}
      {!grouping.available && (
        <p className="notice notice--problem" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <span>Claude isn&apos;t set up on the marketplace, so change requests can&apos;t be grouped into features. Set ANTHROPIC_API_KEY on wms-marketplace.</span>
        </p>
      )}
      {busy && (
        <p className="notice" role="status">
          <Sparkles size={16} aria-hidden="true" />
          <span>Grouping change requests into features: {plural(grouping.waiting, 'change request')} to go.</span>
        </p>
      )}
      {!busy && grouping.problem && (
        <p className="notice notice--problem" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <span>
            {plural(grouping.waiting, 'change request')} couldn&apos;t be grouped: {grouping.problem}
          </span>
        </p>
      )}
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}

      <div className="tiles" aria-label="Totals">
        <Tile label="Features" value={String(dashboard.totals.features)} />
        <Tile label="Change requests accepted" value={String(dashboard.totals.changeRequests)} />
        <Tile label="Customers" value={String(dashboard.totals.customers)} />
        <Tile label="Environments" value={String(dashboard.totals.environments)} />
        <Tile label="Estimated build cost" value={money(dashboard.totals.cost)} />
      </div>

      {dashboard.areas.length === 0 && (
        <div className="card empty">
          <Layers size={28} aria-hidden="true" />
          <p>No features yet.</p>
          <p className="muted">
            {dashboard.totals.changeRequests === 0
              ? 'Features appear here once customers accept change requests in their environments, and the environments are read.'
              : 'The accepted change requests are grouped into features once Claude has looked at them.'}
          </p>
        </div>
      )}

      {dashboard.areas.map((area, index) => (
        <section key={area.area} className="area" aria-labelledby={`area-${index}`}>
          <h2 id={`area-${index}`}>
            {area.area} <span className="muted area__count">{plural(area.features.length, 'feature')}</span>
          </h2>
          <div className="features">
            {area.features.map((feature) => (
              <Link key={feature.id} to={`/features/${feature.id}`} className="card feature">
                <span className="feature__name">{feature.name}</span>
                <span className="muted feature__problem">{feature.problem}</span>
                <span className="reach" aria-hidden="true">
                  <span className="reach__bar" style={{ width: `${(feature.environments / most) * 100}%` }} />
                </span>
                <span className="feature__facts">
                  <span>
                    <strong>{feature.environments}</strong> {feature.environments === 1 ? 'environment' : 'environments'}
                  </span>
                  <span>
                    <strong>{feature.customers}</strong> {feature.customers === 1 ? 'customer' : 'customers'}
                  </span>
                  <span>
                    <strong>{feature.changeRequests}</strong> {feature.changeRequests === 1 ? 'change request' : 'change requests'}
                  </span>
                </span>
                <span className="muted feature__size">
                  About {money(feature.averageCost)} and {tokens(feature.averageTokens)} tokens to build each
                </span>
              </Link>
            ))}
          </div>
        </section>
      ))}
    </>
  );
}

export function Tile({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <div className="card tile">
      <span className="tile__value">{value}</span>
      <span className="muted tile__label">{label}</span>
      {note && <span className="muted tile__note">{note}</span>}
    </div>
  );
}
