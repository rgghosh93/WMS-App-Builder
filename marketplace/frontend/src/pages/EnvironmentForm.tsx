import { useState, type FormEvent } from 'react';
import { errorMessage, fieldErrors, type Environment, type Registration } from '../api';
import { Field } from './Field';

/** Registering a customer environment, or changing one. The key is never shown again once it is given. */
export function EnvironmentForm({
  environment,
  onSave,
  onCancel,
}: {
  environment?: Environment;
  onSave: (registration: Registration) => Promise<void>;
  onCancel: () => void;
}) {
  const [form, setForm] = useState<Registration>({
    customer: environment?.customer ?? '',
    name: environment?.name ?? '',
    url: environment?.url ?? '',
    key: '',
  });
  const [error, setError] = useState<string | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const set = (key: keyof Registration) => (value: string) => setForm((f) => ({ ...f, [key]: value }));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setErrors({});
    try {
      await onSave(form);
    } catch (e) {
      setError(errorMessage(e));
      setErrors(fieldErrors(e));
      setBusy(false);
    }
  };

  return (
    <form className="card form" onSubmit={submit} aria-label={environment ? 'Change environment' : 'Add environment'}>
      <h2>{environment ? 'Change the environment' : 'Add a customer environment'}</h2>
      <div className="form__row">
        <Field label="Customer" value={form.customer} onChange={set('customer')} error={errors.customer} placeholder="Acme Foods" />
        <Field label="Environment" value={form.name} onChange={set('name')} error={errors.name} placeholder="Production" />
      </div>
      <Field
        label="Address"
        value={form.url}
        onChange={set('url')}
        error={errors.url}
        placeholder="https://acme-wms.example.com"
        hint="The environment's https:// address"
      />
      <Field
        label="Marketplace key"
        type="password"
        value={form.key}
        onChange={set('key')}
        error={errors.key}
        autoComplete="off"
        hint={
          environment
            ? 'Leave empty to keep the key it has'
            : "The environment's WMS_MARKETPLACE_KEY: the marketplace reads its change requests with it"
        }
      />
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}
      <div className="button-row">
        <button type="submit" className="button button--primary" disabled={busy}>
          {busy ? 'Reading the environment…' : environment ? 'Save' : 'Add and read it'}
        </button>
        <button type="button" className="button" onClick={onCancel} disabled={busy}>
          Cancel
        </button>
      </div>
    </form>
  );
}
