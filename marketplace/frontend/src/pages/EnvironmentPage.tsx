import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { AlertTriangle, ArrowLeft, Pencil, RefreshCw, Trash2 } from 'lucide-react';
import {
  changeEnvironment,
  day,
  errorMessage,
  getEnvironment,
  listChanges,
  removeEnvironment,
  STATUS_LABEL,
  syncEnvironment,
  when,
  type ChangeLine,
  type Environment,
} from '../api';
import { EnvironmentForm } from './EnvironmentForm';

type Filter = 'accepted' | 'summaries' | 'all';

const FILTERS: { key: Filter; label: string }[] = [
  { key: 'accepted', label: 'Accepted' },
  { key: 'summaries', label: 'With a summary' },
  { key: 'all', label: 'All' },
];

/** A customer environment and its change requests. */
export function EnvironmentPage() {
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const [environment, setEnvironment] = useState<Environment | null>(null);
  const [changes, setChanges] = useState<ChangeLine[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [filter, setFilter] = useState<Filter>('accepted');
  const [search, setSearch] = useState('');
  const [editing, setEditing] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [syncing, setSyncing] = useState(false);

  const load = useCallback(
    (signal?: AbortSignal) =>
      Promise.all([getEnvironment(id, signal), listChanges(id, signal)])
        .then(([found, lines]) => {
          setEnvironment(found);
          setChanges(lines);
          setError(null);
        })
        .catch((e) => {
          if (!signal?.aborted) setError(errorMessage(e));
        }),
    [id],
  );

  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal);
    return () => controller.abort();
  }, [load]);

  if (error && !environment) return <p className="form__error">{error}</p>;
  if (!environment || !changes) return <p className="muted">Loading…</p>;

  const sync = async () => {
    setSyncing(true);
    setActionError(null);
    try {
      await syncEnvironment(id);
      await load();
    } catch (e) {
      setActionError(errorMessage(e));
    } finally {
      setSyncing(false);
    }
  };

  const remove = async () => {
    try {
      await removeEnvironment(id);
      navigate('/environments');
    } catch (e) {
      setActionError(errorMessage(e));
    }
  };

  const words = search.trim().toLowerCase();
  const shown = changes
    .filter((c) => (filter === 'accepted' ? c.acceptedAt !== null : filter === 'summaries' ? c.hasSummary : true))
    .filter((c) => !words || `${c.number} ${c.title} ${c.requestedBy ?? ''}`.toLowerCase().includes(words));

  return (
    <>
      <Link to="/environments" className="back">
        <ArrowLeft size={16} aria-hidden="true" />
        Customer environments
      </Link>
      <header className="page__head">
        <div>
          <p className="muted">{environment.customer}</p>
          <h1>{environment.name}</h1>
          <p className="muted">
            {environment.url} · {environment.lastSyncedAt ? `read ${when(environment.lastSyncedAt)}` : 'not read yet'}
            {environment.builder === false && ' · the App Builder is switched off there'}
          </p>
        </div>
        <div className="button-row">
          <button type="button" className="button" onClick={sync} disabled={syncing}>
            <RefreshCw size={16} aria-hidden="true" />
            {syncing ? 'Reading…' : 'Read it now'}
          </button>
          <button type="button" className="button" onClick={() => setEditing(true)}>
            <Pencil size={16} aria-hidden="true" />
            Change
          </button>
          <button type="button" className="button" onClick={() => setRemoving(true)}>
            <Trash2 size={16} aria-hidden="true" />
            Remove
          </button>
        </div>
      </header>

      {removing && (
        <div className="card confirm" role="group" aria-label="Confirm remove">
          <p>
            Remove {environment.customer} {environment.name} from the marketplace? What was read from it goes too. Nothing changes
            in the environment itself, and you can add it again.
          </p>
          <div className="button-row">
            <button type="button" className="button button--danger" onClick={remove}>
              Remove it
            </button>
            <button type="button" className="button" onClick={() => setRemoving(false)}>
              Keep it
            </button>
          </div>
        </div>
      )}
      {editing && (
        <EnvironmentForm
          environment={environment}
          onSave={async (registration) => {
            await changeEnvironment(id, registration);
            setEditing(false);
            await load();
          }}
          onCancel={() => setEditing(false)}
        />
      )}
      {environment.lastProblem && (
        <p className="notice notice--problem" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <span>
            It couldn&apos;t be read the last time it was tried: {environment.lastProblem}
            {environment.lastSyncedAt && ' What is below is what was read before.'}
          </span>
        </p>
      )}
      {actionError && (
        <p className="form__error" role="alert">
          {actionError}
        </p>
      )}

      <div className="toolbar">
        <div className="chips" role="group" aria-label="Show">
          {FILTERS.map((f) => (
            <button
              key={f.key}
              type="button"
              className={`chip${filter === f.key ? ' chip--on' : ''}`}
              aria-pressed={filter === f.key}
              onClick={() => setFilter(f.key)}
            >
              {f.label}
            </button>
          ))}
        </div>
        <input
          type="search"
          className="search"
          aria-label="Search change requests"
          placeholder="Search by number, title or who asked"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
      </div>

      {shown.length === 0 ? (
        <p className="card empty muted">
          {changes.length === 0 ? 'This environment has no change requests yet.' : 'No change requests match.'}
        </p>
      ) : (
        <table className="table" aria-label="Change requests">
          <thead>
            <tr>
              <th scope="col">Number</th>
              <th scope="col">Change request</th>
              <th scope="col">Status</th>
              <th scope="col">Asked by</th>
              <th scope="col">Accepted</th>
              <th scope="col">Summary</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((c) => (
              <tr key={c.id}>
                <td className="nowrap">{c.number}</td>
                <td>
                  <Link to={`/changes/${c.id}`} className="link">
                    {c.title}
                  </Link>
                </td>
                <td>
                  <span className={`status status--${c.status.toLowerCase()}`}>{STATUS_LABEL[c.status] ?? c.status}</span>
                </td>
                <td>{c.requestedBy ?? '—'}</td>
                <td className="nowrap">{c.acceptedAt ? `${day(c.acceptedAt)} by ${c.acceptedBy}` : '—'}</td>
                <td>{c.hasSummary ? <span className="badge">Written</span> : <span className="muted">—</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
