import { useState, type FormEvent } from 'react';
import { Store } from 'lucide-react';
import { errorMessage, fieldErrors, setUp, signIn, type Session } from '../api';
import { Field } from './Field';

export function SignInPage({ onDone }: { onDone: (session: Session) => void }) {
  const [userId, setUserId] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onDone(await signIn(userId, password));
    } catch (e) {
      setError(errorMessage(e));
      setBusy(false);
    }
  };

  return (
    <main className="center">
      <form className="card sign-in" onSubmit={submit} aria-label="Sign in">
        <p className="brand">
          <Store size={20} aria-hidden="true" />
          WMS Marketplace
        </p>
        <h1>Sign in</h1>
        <Field label="User ID" value={userId} onChange={setUserId} autoComplete="username" />
        <Field label="Password" type="password" value={password} onChange={setPassword} autoComplete="current-password" />
        {error && (
          <p className="form__error" role="alert">
            {error}
          </p>
        )}
        <button type="submit" className="button button--primary" disabled={busy}>
          Sign in
        </button>
      </form>
    </main>
  );
}

/** Making the first administrator, while there is none. */
export function SetUpPage({ keyNeeded, onDone }: { keyNeeded: boolean; onDone: (session: Session) => void }) {
  const [form, setForm] = useState({ userId: '', name: '', password: '', setupKey: '' });
  const [error, setError] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const set = (key: keyof typeof form) => (value: string) => setForm((f) => ({ ...f, [key]: value }));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setErrors({});
    try {
      onDone(await setUp(form));
    } catch (e) {
      setError(errorMessage(e));
      setErrors(fieldErrors(e));
      setBusy(false);
    }
  };

  return (
    <main className="center">
      <form className="card sign-in" onSubmit={submit} aria-label="Set up the marketplace">
        <p className="brand">
          <Store size={20} aria-hidden="true" />
          WMS Marketplace
        </p>
        <h1>Set up the marketplace</h1>
        <p className="muted">There is no administrator yet. Make yourself the first one; you can add the rest of R&amp;D after.</p>
        <Field label="Your name" value={form.name} onChange={set('name')} error={errors.name} autoComplete="name" />
        <Field label="User ID" value={form.userId} onChange={set('userId')} error={errors.userId} autoComplete="username" />
        <Field
          label="Password"
          type="password"
          value={form.password}
          onChange={set('password')}
          error={errors.password}
          hint="At least 12 characters"
          autoComplete="new-password"
        />
        {keyNeeded && (
          <Field
            label="Setup key"
            type="password"
            value={form.setupKey}
            onChange={set('setupKey')}
            error={errors.setupKey}
            hint="MARKETPLACE_SETUP_KEY, from the service's environment settings"
          />
        )}
        {error && (
          <p className="form__error" role="alert">
            {error}
          </p>
        )}
        <button type="submit" className="button button--primary" disabled={busy}>
          Set up
        </button>
      </form>
    </main>
  );
}
