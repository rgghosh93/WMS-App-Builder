import { useCallback, useEffect, useState } from 'react';
import { NavLink, Route, Routes } from 'react-router-dom';
import { LogOut, Store } from 'lucide-react';
import { errorMessage, getSession, signOut, SIGNED_OUT, type Session } from './api';
import { SetUpPage, SignInPage } from './pages/SignIn';
import { EnvironmentsPage } from './pages/EnvironmentsPage';
import { EnvironmentPage } from './pages/EnvironmentPage';
import { ChangePage } from './pages/ChangePage';
import { AdminsPage } from './pages/AdminsPage';
import { DashboardPage } from './pages/DashboardPage';
import { FeaturePage } from './pages/FeaturePage';

/** The marketplace: R&D signs in and sees every customer environment's change requests. */
export function App() {
  const [session, setSession] = useState<Session | null>(null);
  const [error, setError] = useState<string | null>(null);

  const look = useCallback(
    (signal?: AbortSignal) =>
      getSession(signal)
        .then((found) => {
          setSession(found);
          setError(null);
        })
        .catch((e) => {
          if (!signal?.aborted) setError(errorMessage(e));
        }),
    [],
  );

  useEffect(() => {
    const controller = new AbortController();
    look(controller.signal);
    const again = () => look();
    window.addEventListener(SIGNED_OUT, again);
    return () => {
      controller.abort();
      window.removeEventListener(SIGNED_OUT, again);
    };
  }, [look]);

  if (!session) {
    return <main className="center">{error ? <p className="form__error">{error}</p> : <p className="muted">Loading…</p>}</main>;
  }
  if (session.setupNeeded) return <SetUpPage keyNeeded={session.setupKeyNeeded} onDone={setSession} />;
  if (!session.signedIn) return <SignInPage onDone={setSession} />;

  const out = async () => {
    try {
      await signOut();
    } finally {
      look();
    }
  };

  return (
    <div className="shell">
      <header className="topbar">
        <span className="brand">
          <Store size={20} aria-hidden="true" />
          WMS Marketplace
        </span>
        <nav aria-label="Main" className="topbar__nav">
          <NavLink to="/" end>
            Features
          </NavLink>
          <NavLink to="/environments">Customer environments</NavLink>
          <NavLink to="/admins">Administrators</NavLink>
        </nav>
        <span className="topbar__user">
          <span className="muted">{session.signedIn.name}</span>
          <button type="button" className="button button--quiet" onClick={out}>
            <LogOut size={16} aria-hidden="true" />
            Sign out
          </button>
        </span>
      </header>
      <main className="page">
        <Routes>
          <Route path="/" element={<DashboardPage />} />
          <Route path="/features/:id" element={<FeaturePage />} />
          <Route path="/environments" element={<EnvironmentsPage />} />
          <Route path="/environments/:id" element={<EnvironmentPage />} />
          <Route path="/changes/:id" element={<ChangePage />} />
          <Route path="/admins" element={<AdminsPage me={session.signedIn} />} />
          <Route path="*" element={<p className="muted">There is no such page.</p>} />
        </Routes>
      </main>
    </div>
  );
}
