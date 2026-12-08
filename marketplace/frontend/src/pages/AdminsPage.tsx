import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Plus, Trash2 } from 'lucide-react';
import { addAdmin, changePassword, day, errorMessage, fieldErrors, listAdmins, removeAdmin, type Admin, type SignedIn } from '../api';
import { Field } from './Field';

/** R&D's administrators of the marketplace, and your own password. */
export function AdminsPage({ me }: { me: SignedIn }) {
  const [admins, setAdmins] = useState<Admin[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);

  const load = useCallback(
    (signal?: AbortSignal) =>
      listAdmins(signal)
        .then((found) => {
          setAdmins(found);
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

  const remove = async (admin: Admin) => {
    if (!window.confirm(`Remove ${admin.name} (${admin.userId})? They can't sign in to the marketplace any more.`)) return;
    try {
      await removeAdmin(admin.id);
      await load();
    } catch (e) {
      setError(errorMessage(e));
    }
  };

  return (
    <>
      <header className="page__head">
        <div>
          <h1>Administrators</h1>
          <p className="muted">The people in R&amp;D who can use the marketplace. Each of them can add and remove the others.</p>
        </div>
        {!adding && (
          <button type="button" className="button button--primary" onClick={() => setAdding(true)}>
            <Plus size={16} aria-hidden="true" />
            Add administrator
          </button>
        )}
      </header>
      {adding && (
        <NewAdmin
          onDone={async () => {
            setAdding(false);
            await load();
          }}
          onCancel={() => setAdding(false)}
        />
      )}
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}
      {admins && (
        <table className="table" aria-label="Administrators">
          <thead>
            <tr>
              <th scope="col">Name</th>
              <th scope="col">User ID</th>
              <th scope="col">Added</th>
              <th scope="col">
                <span className="visually-hidden">Remove</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {admins.map((admin) => (
              <tr key={admin.id}>
                <td>
                  {admin.name}
                  {admin.id === me.id && <span className="muted"> (you)</span>}
                </td>
                <td>{admin.userId}</td>
                <td>
                  {day(admin.createdAt)}
                  {admin.createdBy && ` by ${admin.createdBy}`}
                </td>
                <td className="right">
                  {admin.id !== me.id && (
                    <button type="button" className="button button--quiet" onClick={() => remove(admin)} aria-label={`Remove ${admin.name}`}>
                      <Trash2 size={16} aria-hidden="true" />
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <OwnPassword />
    </>
  );
}

function NewAdmin({ onDone, onCancel }: { onDone: () => Promise<void>; onCancel: () => void }) {
  const [form, setForm] = useState({ userId: '', name: '', password: '' });
  const [error, setError] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const set = (key: keyof typeof form) => (value: string) => setForm((f) => ({ ...f, [key]: value }));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setErrors({});
    try {
      await addAdmin(form);
      await onDone();
    } catch (e) {
      setError(errorMessage(e));
      setErrors(fieldErrors(e));
    }
  };

  return (
    <form className="card form" onSubmit={submit} aria-label="Add administrator">
      <h2>Add an administrator</h2>
      <div className="form__row">
        <Field label="Name" value={form.name} onChange={set('name')} error={errors.name} />
        <Field label="User ID" value={form.userId} onChange={set('userId')} error={errors.userId} />
      </div>
      <Field
        label="Password"
        type="password"
        value={form.password}
        onChange={set('password')}
        error={errors.password}
        hint="At least 12 characters. Tell them it, and ask them to change it."
        autoComplete="new-password"
      />
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}
      <div className="button-row">
        <button type="submit" className="button button--primary">
          Add
        </button>
        <button type="button" className="button" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </form>
  );
}

function OwnPassword() {
  const [current, setCurrent] = useState('');
  const [chosen, setChosen] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [done, setDone] = useState(false);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setErrors({});
    setDone(false);
    try {
      await changePassword(current, chosen);
      setCurrent('');
      setChosen('');
      setDone(true);
    } catch (e) {
      setError(errorMessage(e));
      setErrors(fieldErrors(e));
    }
  };

  return (
    <form className="card form" onSubmit={submit} aria-label="Your password">
      <h2>Your password</h2>
      <div className="form__row">
        <Field label="Current password" type="password" value={current} onChange={setCurrent} error={errors.current} autoComplete="current-password" />
        <Field label="New password" type="password" value={chosen} onChange={setChosen} error={errors.password} autoComplete="new-password" />
      </div>
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}
      {done && (
        <p className="notice" role="status">
          Your password is changed.
        </p>
      )}
      <div className="button-row">
        <button type="submit" className="button">
          Change password
        </button>
      </div>
    </form>
  );
}
