import { useCallback, useEffect, useState } from 'react';
import { Link, NavLink, Navigate, useParams } from 'react-router-dom';
import { AlertOctagon, AlertTriangle, CheckCircle2, ChevronRight, RefreshCw } from 'lucide-react';
import { getDashboard, PERIODS, type Attention, type Dashboard, type Figure, type Period, type Tone } from '../../api/dashboards';
import { errorMessage } from '../../api/http';
import { ChartCard, formatNumber } from './DashboardCharts';

/** How often a dashboard is worked out again while it is open. */
export const REFRESH_MS = 60_000;

/** The dashboards, in the order they are shown. */
export const DASHBOARDS = [
  { id: 'inbound', title: 'Inbound' },
  { id: 'outbound', title: 'Outbound' },
  { id: 'inventory', title: 'Inventory Control' },
  { id: 'replenishment', title: 'Replenishment' },
];

const TONE: Record<Tone, { label: string; Icon: typeof CheckCircle2 } | null> = {
  NEUTRAL: null,
  GOOD: { label: 'All clear', Icon: CheckCircle2 },
  WARNING: { label: 'Needs attention', Icon: AlertTriangle },
  CRITICAL: { label: 'Urgent', Icon: AlertOctagon },
};

/** Operational dashboards for the facility you are working in: inbound, outbound, inventory control and replenishment. */
export function DashboardsPage() {
  const { id } = useParams();
  if (!id) return <Navigate to="/reporting/dashboards/inbound" replace />;
  if (!DASHBOARDS.some((d) => d.id === id)) return <Navigate to="/reporting/dashboards/inbound" replace />;

  return (
    <div className="page page--wide">
      <nav className="breadcrumb" aria-label="Breadcrumb">
        <Link to="/">Home</Link>
        <span aria-hidden="true">/</span>
        <span>Reporting</span>
        <span aria-hidden="true">/</span>
        <span aria-current="page">Dashboards</span>
      </nav>
      <header className="page__header">
        <div>
          <h1>Dashboards</h1>
          <p className="muted">How the warehouse is doing right now, in the facility you are working in.</p>
        </div>
      </header>

      <nav className="dash-tabs" aria-label="Dashboards">
        {DASHBOARDS.map((d) => (
          <NavLink key={d.id} to={`/reporting/dashboards/${d.id}`} className={({ isActive }) => `dash-tab${isActive ? ' dash-tab--on' : ''}`}>
            {d.title}
          </NavLink>
        ))}
      </nav>

      <DashboardView key={id} id={id} />
    </div>
  );
}

function DashboardView({ id }: { id: string }) {
  const [dashboard, setDashboard] = useState<Dashboard | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [days, setDays] = useState<Period>(14);

  const load = useCallback(
    (signal?: AbortSignal) => {
      setLoading(true);
      return getDashboard(id, signal, days)
        .then((found) => {
          setDashboard(found);
          setError(null);
        })
        .catch((e) => {
          if (!signal?.aborted) setError(errorMessage(e));
        })
        .finally(() => setLoading(false));
    },
    [id, days],
  );

  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal);
    const handle = setInterval(() => load(), REFRESH_MS);
    return () => {
      controller.abort();
      clearInterval(handle);
    };
  }, [load]);

  if (error && !dashboard) {
    return (
      <div className="notice" role="alert">
        <p>{error}</p>
        <button type="button" className="button" onClick={() => load()}>
          Try again
        </button>
      </div>
    );
  }
  if (!dashboard) return <p className="muted">Loading…</p>;

  return (
    <div className="dash">
      <div className="dash__as-of muted">
        Updated {new Date(dashboard.asOf).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
        <button type="button" className="link-button link-button--small" onClick={() => load()} disabled={loading}>
          <RefreshCw size={13} aria-hidden="true" className={loading ? 'spin' : undefined} />
          Refresh
        </button>
        <label className="dash__period">
          Charts over
          <select value={days} onChange={(e) => setDays(Number(e.target.value) as Period)}>
            {PERIODS.map((p) => (
              <option key={p} value={p}>
                last {p} days
              </option>
            ))}
          </select>
        </label>
      </div>

      <section className="dash-figures" aria-label={`${dashboard.title} figures`}>
        {dashboard.figures.map((figure) => (
          <FigureTile key={figure.key} figure={figure} />
        ))}
      </section>

      <div className="dash-charts">
        {dashboard.charts.map((chart) => (
          <ChartCard key={chart.key} chart={chart} />
        ))}
      </div>

      <div className="dash-lists">
        {dashboard.attention.map((list) => (
          <AttentionList key={list.key} list={list} />
        ))}
      </div>
    </div>
  );
}

/** A headline number: what it is, the number, and whether it wants doing something about. */
function FigureTile({ figure }: { figure: Figure }) {
  const tone = TONE[figure.tone];
  const body = (
    <>
      <span className="dash-figure__label">{figure.label}</span>
      <span className="dash-figure__value">
        {figure.value === null ? '—' : formatNumber(figure.value)}
        {figure.value !== null && <span className="dash-figure__unit">{figure.unit === '%' ? '%' : ` ${figure.unit}`}</span>}
      </span>
      <span className="dash-figure__hint muted">{figure.hint}</span>
      {tone && (
        <span className={`dash-tone dash-tone--${figure.tone.toLowerCase()}`}>
          <tone.Icon size={13} aria-hidden="true" />
          {tone.label}
        </span>
      )}
    </>
  );
  return figure.link ? (
    <Link to={figure.link} className="dash-figure dash-figure--link">
      {body}
    </Link>
  ) : (
    <div className="dash-figure">{body}</div>
  );
}

/** What wants looking at, most pressing first, each going to where it can be dealt with. */
function AttentionList({ list }: { list: Attention }) {
  return (
    <section className="dash-card" aria-label={list.title}>
      <header className="dash-card__head">
        <h3>{list.title}</h3>
        {list.rows.length > 0 && <span className="muted">{list.rows.length === 8 ? 'First 8' : list.rows.length}</span>}
      </header>
      {list.rows.length === 0 ? (
        <p className="dash-clear">
          <CheckCircle2 size={16} aria-hidden="true" />
          {list.empty}
        </p>
      ) : (
        <ul className="dash-rows">
          {list.rows.map((row, i) => {
            const tone = TONE[row.tone];
            const content = (
              <>
                <span className="dash-row__text">
                  <span className="dash-row__title">{row.title}</span>
                  <span className="muted dash-row__sub">{row.subtitle}</span>
                </span>
                <span className={`dash-tone dash-tone--${row.tone.toLowerCase()}`}>
                  {tone && <tone.Icon size={13} aria-hidden="true" />}
                  {row.detail}
                </span>
                {row.link && <ChevronRight size={16} aria-hidden="true" className="dash-row__go" />}
              </>
            );
            return (
              <li key={i}>
                {row.link ? (
                  <Link to={row.link} className="dash-row">
                    {content}
                  </Link>
                ) : (
                  <div className="dash-row">{content}</div>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
