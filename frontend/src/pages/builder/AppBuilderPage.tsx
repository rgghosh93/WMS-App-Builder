import { useCallback, useEffect, useRef, useState, type ClipboardEvent, type DragEvent, type FormEvent, type KeyboardEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { Archive, CheckCircle2, ClipboardCheck, Database, ExternalLink, FlaskConical, FileText, Hammer, ImagePlus, MessageCircleQuestion, Paperclip, Play, Plus, RotateCcw, Send, ShieldAlert, Square, X } from 'lucide-react';
import {
  acceptChange,
  answerQuestions,
  approvePlan,
  discardChange,
  reopenChange,
  builderStatus,
  getChange,
  documentUrl,
  imageUrl,
  listChanges,
  markSeen,
  sayToAgent,
  startRegression,
  startChange,
  startPreview,
  stopAgent,
  stopPreview,
  type Block,
  type BuilderStatus,
  type ChangeDetail,
  type Regression,
  type ChangeSummary,
  FUNCTIONAL_AREAS,
  type Entry,
  type Picture,
  type Attachment,
  writeSummary,
} from '../../api/builder';
import { attach, PICTURE_TYPES, PICTURES_AT_A_TIME, type Attached } from './pictures';
import { DOCUMENT_TYPES, DOCUMENTS_AT_A_TIME, openDocument, sizeOf, type Opened } from './documents';
import { errorMessage } from '../../api/http';
import { QuestionsModal } from './QuestionsModal';
import { BUILDER_SEEN } from './NotificationBell';
import { RichText } from './RichText';
import { readReport, SummaryCard } from './ChangeSummary';
import { PlanCard, readPlan, type PlanState } from './PlanCard';
import { FinalSummaryPage } from './FinalSummary';

const DEV_MODE = 'wms.builder.developerMode';

/** Developer mode is a choice remembered on this computer; it is off until a developer turns it on. */
function useDeveloperMode(): [boolean, (on: boolean) => void] {
  const [on, setOn] = useState(() => {
    try {
      return window.localStorage.getItem(DEV_MODE) === 'on';
    } catch {
      return false;
    }
  });
  const set = (value: boolean) => {
    setOn(value);
    try {
      window.localStorage.setItem(DEV_MODE, value ? 'on' : 'off');
    } catch {
      // Not remembered; it still applies now.
    }
  };
  return [on, set];
}

/** How often a change request the agent is working on is looked at again. */
export const POLL_MS = 1500;

/**
 * The App Builder: change requests on the left, and the conversation with the agent about the one open on the right.
 * People describe what they want; the agent asks what it needs to know, builds it, and says what it did.
 */
export function AppBuilderPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const [changes, setChanges] = useState<ChangeSummary[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [listKey, setListKey] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    listChanges(controller.signal)
      .then((found) => {
        setChanges(found);
        setListError(null);
      })
      .catch((error) => {
        if (!controller.signal.aborted) setListError(errorMessage(error));
      });
    return () => controller.abort();
  }, [listKey]);

  const refreshList = useCallback(() => setListKey((k) => k + 1), []);
  const [status, setStatus] = useState<BuilderStatus | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    builderStatus(controller.signal)
      .then(setStatus)
      .catch(() => undefined);
    return () => controller.abort();
  }, []);

  return (
    <div className="page page--wide">
      <nav className="breadcrumb" aria-label="Breadcrumb">
        <Link to="/">Home</Link>
        <span aria-hidden="true">/</span>
        <span>Administration</span>
        <span aria-hidden="true">/</span>
        <span aria-current="page">App Builder</span>
      </nav>

      <header className="page__header">
        <div>
          <h1>App Builder</h1>
          <p className="muted">Describe a change to the WMS. The agent asks what it needs to know, builds it, and tests it.</p>
        </div>
        <button type="button" className="button button--primary" onClick={() => navigate('/builder')}>
          <Plus size={16} aria-hidden="true" />
          New change
        </button>
      </header>

      <div className="builder">
        <aside className="builder__list" aria-label="Change requests">
          {listError && <p className="form__error">{listError}</p>}
          {changes === null && !listError && <p className="muted">Loading…</p>}
          {changes?.length === 0 && <p className="muted">No change requests yet.</p>}
          {changes && changes.some((c) => c.status !== 'DISCARDED') && (
            <ByArea changes={changes.filter((c) => c.status !== 'DISCARDED')} openId={id} />
          )}
          {changes && changes.some((c) => c.status === 'DISCARDED') && (
            <>
              <h2 className="builder__list-heading">Closed</h2>
              <ChangeList label="Closed change requests" changes={changes.filter((c) => c.status === 'DISCARDED')} openId={id} />
            </>
          )}
        </aside>

        <section className="builder__main">
          {id ? (
            <Conversation key={id} id={id} status={status} onChanged={refreshList} />
          ) : (
            <NewChange
              onStarted={(detail) => {
                refreshList();
                navigate(`/builder/${detail.change.id}`);
              }}
            />
          )}
        </section>
      </div>
    </div>
  );
}

/** Open change requests under the functional area of the WMS each is about, in the order a warehouse works. */
function ByArea({ changes, openId }: { changes: ChangeSummary[]; openId?: string }) {
  const areas = [...FUNCTIONAL_AREAS, ...changes.map((c) => c.area).filter((a) => !FUNCTIONAL_AREAS.includes(a))];
  return (
    <>
      {areas
        .map((area) => [area, changes.filter((c) => (c.area || 'Other') === area)] as const)
        .filter(([, inArea]) => inArea.length > 0)
        .map(([area, inArea]) => (
          <section key={area} className="builder__area" aria-label={area}>
            <h2 className="builder__list-heading">
              {area} <span className="builder__area-count">{inArea.length}</span>
            </h2>
            <ChangeList label={`${area} change requests`} changes={inArea} openId={openId} />
          </section>
        ))}
    </>
  );
}

function ChangeList({ label, changes, openId }: { label: string; changes: ChangeSummary[]; openId?: string }) {
  return (
    <ul aria-label={label}>
      {changes.map((change) => (
        <li key={change.id}>
          <Link
            to={`/builder/${change.id}`}
            className={`builder__item${change.id === openId ? ' builder__item--open' : ''}${change.status === 'DISCARDED' ? ' builder__item--closed' : ''}`}
            aria-current={change.id === openId ? 'page' : undefined}
          >
            <span className="builder__item-title">{change.title}</span>
            <span className="muted builder__item-sub">
              {change.number} · {change.working ? 'Agent working' : change.planning && change.status === 'DRAFTING' ? 'Planning' : STATUS_LABEL[change.status]}{' '}
              · {change.requestedBy}
            </span>
          </Link>
        </li>
      ))}
    </ul>
  );
}

function NewChange({ onStarted }: { onStarted: (detail: ChangeDetail) => void }) {
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const send = async (text: string, pictures: Picture[], documents: Attachment[]) => {
    setSending(true);
    setError(null);
    try {
      onStarted(await startChange(text, pictures, documents));
      return true;
    } catch (e) {
      setError(errorMessage(e));
      setSending(false);
      return false;
    }
  };

  return (
    <div className="builder__new">
      <h2>What would you like to change?</h2>
      <p className="muted">
        Say it the way you'd tell a colleague, for example: "When receiving chilled items, ask for the temperature on arrival and
        don't let the LPN close without it." If you have a requirements document that already says what to build, attach it;
        the agent will plan from it.
      </p>
      <Composer label="Describe the change" busy={sending} onSend={send} placeholder="Describe the change" wordsNeeded />
      {error && <p className="form__error">{error}</p>}
    </div>
  );
}

function Conversation({ id, status, onChanged }: { id: string; status: BuilderStatus | null; onChanged: () => void }) {
  const [detail, setDetail] = useState<ChangeDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sendError, setSendError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const wasWorking = useRef(false);
  const [developerMode, setDeveloperMode] = useDeveloperMode();
  /** The questions the person closed the form for; it opens by itself only for new ones. */
  const [setAside, setSetAside] = useState<string | null>(null);
  const [summaryOpen, setSummaryOpen] = useState(false);
  const end = useRef<HTMLDivElement>(null);

  const load = useCallback(
    (signal?: AbortSignal) =>
      getChange(id, signal)
        .then((found) => {
          setDetail(found);
          setError(null);
          if (wasWorking.current && !found.change.working) onChanged();
          wasWorking.current = found.change.working;
        })
        .catch((e) => {
          if (!signal?.aborted) setError(errorMessage(e));
        }),
    [id, onChanged],
  );

  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal);
    return () => controller.abort();
  }, [load]);

  const working = detail?.change.working ?? false;
  const accepted = detail?.change.status === 'ACCEPTED';
  const previewStarting =
    detail?.preview?.state === 'STARTING' ||
    detail?.regression?.state === 'RUNNING' ||
    detail?.summary?.state === 'WRITING';
  useEffect(() => {
    if (!working && !previewStarting) return;
    const handle = setInterval(() => load(), POLL_MS);
    return () => clearInterval(handle);
  }, [working, previewStarting, load]);

  // Looking at it is what it needed from you: the bell stops counting it.
  const loaded = detail !== null;
  useEffect(() => {
    if (!loaded || working) return;
    markSeen(id)
      .then(() => window.dispatchEvent(new Event(BUILDER_SEEN)))
      .catch(() => undefined);
  }, [id, loaded, working]);

  const entryCount = detail?.entries.length ?? 0;
  useEffect(() => {
    end.current?.scrollIntoView?.({ block: 'end' });
  }, [entryCount, working]);

  const say = async (text: string, pictures: Picture[] = [], documents: Attachment[] = []) => {
    setSending(true);
    setSendError(null);
    try {
      const updated = await sayToAgent(id, text, pictures, documents);
      setDetail(updated);
      wasWorking.current = updated.change.working;
      onChanged();
      return true;
    } catch (e) {
      setSendError(errorMessage(e));
      return false;
    } finally {
      setSending(false);
    }
  };

  const stop = async () => {
    try {
      setDetail(await stopAgent(id));
    } catch (e) {
      setSendError(errorMessage(e));
    }
  };

  const act = async (action: () => Promise<ChangeDetail>, after?: () => void) => {
    setSendError(null);
    try {
      setDetail(await action());
      after?.();
    } catch (e) {
      setSendError(errorMessage(e));
    }
  };

  if (error && !detail) return <p className="form__error">{error}</p>;
  if (!detail) return <p className="muted">Loading…</p>;

  // Only developers who have turned on developer mode see how the change is built (AB-30, AB-37).
  const technical = detail.developer && developerMode;
  const results = new Map<string, Extract<Block, { type: 'tool_result' }>>();
  detail.entries.forEach((entry) =>
    entry.blocks.forEach((block) => {
      if (block.type === 'tool_result') results.set(block.callId, block);
    }),
  );

  return (
    <div className="builder__conversation">
      <header className="builder__head">
        <div>
          <h2>{detail.change.title}</h2>
          <p className="muted">
            {detail.change.number} · asked by {detail.change.requestedBy} ·{' '}
            <Stage change={detail.change} />
          </p>
        </div>
        {detail.discarded ? (
          <button type="button" className="button" onClick={() => act(() => reopenChange(id), onChanged)}>
            <RotateCcw size={16} aria-hidden="true" />
            Reopen
          </button>
        ) : (
          <ChangeActions
            detail={detail}
            status={status}
            onPreview={() => act(() => startPreview(id))}
            onAccept={() => act(() => acceptChange(id), onChanged)}
            onRegression={() => act(() => startRegression(id))}
            onDiscard={(reason) => act(() => discardChange(id, reason), onChanged)}
            onSummary={() => {
              setSummaryOpen(true);
              if (!detail.summary) act(() => writeSummary(id));
            }}
          />
        )}
      </header>
      {summaryOpen && (
        <FinalSummaryPage
          status={detail.summary}
          title={detail.change.title}
          number={detail.change.number}
          onWrite={() => act(() => writeSummary(id))}
          onClose={() => setSummaryOpen(false)}
        />
      )}

      {detail.discarded && (
        <p className="notice-info builder__closed" role="status">
          Closed by {detail.discarded.by} on {new Date(detail.discarded.at).toLocaleString()}
          {detail.discarded.reason ? `: ${detail.discarded.reason}` : '.'}
          {detail.accepted && ` It is still in ${detail.accepted.into}; closing it doesn't take it out.`}
        </p>
      )}

      {detail.questions && !working && (
        <>
          <div className="builder__waiting" role="status">
            <MessageCircleQuestion size={18} aria-hidden="true" />
            <span>
              The agent is waiting for your {detail.questions.questions.length === 1 ? 'answer' : 'answers'} before it builds
              anything.
            </span>
            <button type="button" className="button button--primary" onClick={() => setSetAside(null)}>
              Answer
            </button>
          </div>
          {setAside !== detail.questions.callId && (
            <QuestionsModal
              key={detail.questions.callId}
              pending={detail.questions}
              onClose={() => setSetAside(detail.questions!.callId)}
              onSend={async (answers) => {
                const updated = await answerQuestions(id, detail.questions!.callId, answers);
                setDetail(updated);
                wasWorking.current = updated.change.working;
                onChanged();
              }}
            />
          )}
        </>
      )}
      {detail.change.planning && !working && !detail.questions && !detail.discarded && detail.plan.latest && (
        <div className="builder__waiting" role="status">
          <MessageCircleQuestion size={18} aria-hidden="true" />
          <span>
            The plan is ready. Read it, then approve it to start building, or tell the agent what to change or add.
          </span>
        </div>
      )}
      {detail.accepted && <AcceptedNote detail={detail} />}
      {detail.regression && (
        <RegressionPanel
          detail={detail}
          onRun={() => act(() => startRegression(id))}
          onFix={() => act(() => sayToAgent(id, fixRequest(detail.regression!)))}
          error={sendError}
        />
      )}
      {detail.preview && (
        <PreviewPanel
          detail={detail}
          onRestart={(keepData) => act(() => startPreview(id, keepData))}
          onStop={() => act(() => stopPreview(id))}
        />
      )}

      <ol className="builder__entries" aria-label="Conversation">
        {turns(detail.entries, technical).map((turn) =>
          'work' in turn ? (
            <li key={turn.key} className="turn turn--agent">
              <WorkLine calls={turn.work} results={results} />
            </li>
          ) : (
            <li key={turn.entry.seq} className={turn.entry.role === 'PERSON' ? 'turn turn--person' : 'turn turn--agent'}>
              <EntryView
                entry={turn.entry}
                results={results}
                change={detail.change}
                technical={technical}
                planState={(callId) => planState(detail, callId)}
                onApprovePlan={
                  detail.change.planning && !working && !detail.questions && !detail.discarded && !accepted
                    ? (callId) => act(() => approvePlan(id, callId), onChanged)
                    : null
                }
              />
            </li>
          ),
        )}
      </ol>

      {working && (
        <div className="builder__working" role="status">
          <span className="builder__dot" aria-hidden="true" />
          {currentPurpose(detail) ? `Working on it: ${currentPurpose(detail)}…` : 'The agent is working on this…'}
          <button type="button" className="button" onClick={stop}>
            <Square size={14} aria-hidden="true" />
            Stop
          </button>
        </div>
      )}
      {!working && detail.lastProblem && (
        <div className="notice" role="alert">
          <p>{detail.lastProblem}</p>
        </div>
      )}
      <div ref={end} />

      {!detail.discarded && !accepted && (
        <Composer
          label="Reply to the agent"
          placeholder={
            working
              ? 'You can reply once the agent has finished'
              : detail.questions
                ? 'Or answer the questions in your own words'
                : detail.change.planning && detail.plan.latest
                  ? 'Ask about the plan, or say what to change or add'
                  : 'Reply, or ask for more changes'
          }
          busy={sending}
          disabled={working}
          onSend={say}
        />
      )}
      {sendError && <p className="form__error">{sendError}</p>}

      {detail.developer && (
        <label className="dev-mode">
          <input type="checkbox" checked={developerMode} onChange={(e) => setDeveloperMode(e.target.checked)} />
          Developer mode
          <span className="muted"> shows the code, files and test results behind each step</span>
        </label>
      )}
      {technical && (
        <details className="builder__dev">
          <summary>Developer details</summary>
          <DeveloperDetails detail={detail} />
        </details>
      )}
    </div>
  );
}

const CHANGE_KIND: Record<string, { label: string; className: string }> = {
  M: { label: 'Changed', className: 'file-kind--changed' },
  A: { label: 'Added', className: 'file-kind--added' },
  D: { label: 'Deleted', className: 'file-kind--deleted' },
};

/** One line of the files list, "M path", split into what happened, the file's name and its folder. */
export function fileChange(line: string) {
  const [code, ...rest] = line.split(' ');
  const path = rest.join(' ');
  const cut = path.lastIndexOf('/');
  return {
    kind: CHANGE_KIND[code.charAt(0)] ?? {
      label: code,
      className: 'file-kind--changed',
    },
    name: path.slice(cut + 1),
    folder: cut >= 0 ? path.slice(0, cut) : '',
  };
}

/** Where the change is in git, what it cost in tokens, and which files it touches. For developers; hidden by default. */
function DeveloperDetails({ detail }: { detail: ChangeDetail }) {
  const files = detail.files.map(fileChange);
  const counts = Object.values(CHANGE_KIND)
    .map((kind) => [kind.label.toLowerCase(), files.filter((f) => f.kind.label === kind.label).length] as const)
    .filter(([, n]) => n > 0)
    .map(([label, n]) => `${n} ${label}`);
  return (
    <div className="dev">
      <dl className="dev__facts">
        <div>
          <dt>Branch</dt>
          <dd>
            <code>{detail.branch}</code>
          </dd>
        </div>
        <div>
          <dt>Model use</dt>
          <dd>
            {detail.inputTokens.toLocaleString()} tokens in · {detail.outputTokens.toLocaleString()} out
          </dd>
        </div>
      </dl>
      <h3 className="dev__heading">
        Files <span className="muted">{files.length === 0 ? 'none changed yet' : `${files.length}: ${counts.join(', ')}`}</span>
      </h3>
      {files.length > 0 && (
        <ul className="dev__files" aria-label="Files changed">
          {files.map((file) => (
            <li key={`${file.folder}/${file.name}`}>
              <span className={`file-kind ${file.kind.className}`}>{file.kind.label}</span>
              <span className="dev__file">
                <span className="dev__name">{file.name}</span>
                {file.folder && <span className="dev__folder">{file.folder}</span>}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

const STATUS_LABEL: Record<ChangeSummary['status'], string> = {
  DRAFTING: 'Drafting',
  ACCEPTED: 'Accepted',
  IN_REVIEW: 'In review',
  RELEASED: 'Released',
  DISCARDED: 'Discarded',
};

/** Where the change request is: while it is drafted, planning or building; after that, its status. */
function Stage({ change }: { change: ChangeSummary }) {
  const stage = change.status !== 'DRAFTING' ? change.status.toLowerCase() : change.planning ? 'planning' : 'building';
  const label = change.status !== 'DRAFTING' ? STATUS_LABEL[change.status] : change.planning ? 'Planning' : 'Building';
  return <span className={`stage stage--${stage}`}>{label}</span>;
}

/** Trying the change, and putting it into the environment changes are tried out in together. */
function ChangeActions({
  detail,
  status,
  onPreview,
  onAccept,
  onRegression,
  onDiscard,
  onSummary,
}: {
  detail: ChangeDetail;
  status: BuilderStatus | null;
  onPreview: () => void;
  onAccept: () => Promise<void>;
  onRegression: () => Promise<void>;
  onDiscard: (reason: string | null) => Promise<void>;
  /** Opens the final summary of an accepted change request, writing it first if there is none. */
  onSummary: () => void;
}) {
  const [confirming, setConfirming] = useState(false);
  const [accepting, setAccepting] = useState(false);
  const [discarding, setDiscarding] = useState(false);
  const [reason, setReason] = useState('');
  const [closing, setClosing] = useState(false);
  const busy = detail.change.working;
  const nothing = detail.files.length === 0;
  const acceptedAsIs = detail.accepted?.upToDate ?? false;
  const into = status?.acceptBranch ?? 'builder';
  const tests = detail.regression;
  const testing = tests?.state === 'RUNNING';
  const testsCount = tests?.upToDate && (tests.state === 'PASSED' || tests.state === 'FAILED') ? tests.state : null;

  // Accepted is done: it has its final summary and can still be previewed, but nothing more is changed, tested or accepted.
  if (detail.change.status === 'ACCEPTED') {
    return (
      <div className="button-row">
        <button type="button" className="button button--primary" onClick={onSummary}>
          <ClipboardCheck size={16} aria-hidden="true" />
          Change request summary
        </button>
        {status?.previews && !detail.preview && !nothing && (
          <button type="button" className="button" onClick={onPreview} disabled={busy}>
            <Play size={16} aria-hidden="true" />
            Preview
          </button>
        )}
      </div>
    );
  }

  if (discarding) {
    return (
      <div className="builder__confirm" role="group" aria-label="Confirm close">
        <p>
          Closing stops the agent and the preview. You can reopen it later.
          {detail.accepted && ` It stays in ${detail.accepted.into}: closing doesn't take it out.`}
        </p>
        <textarea
          aria-label="Why it is being closed"
          placeholder="Why, if you'd like to say (optional)"
          rows={2}
          maxLength={500}
          value={reason}
          onChange={(e) => setReason(e.target.value)}
        />
        <div className="button-row">
          <button type="button" className="button" onClick={() => setDiscarding(false)} disabled={closing}>
            Cancel
          </button>
          <button
            type="button"
            className="button button--danger"
            disabled={closing}
            onClick={async () => {
              setClosing(true);
              await onDiscard(reason.trim() || null);
              setClosing(false);
              setDiscarding(false);
            }}
          >
            {closing ? 'Closing…' : 'Close change request'}
          </button>
        </div>
      </div>
    );
  }

  if (confirming) {
    return (
      <div className="builder__confirm" role="group" aria-label="Confirm accept">
        <p>
          Accepting puts this change into <strong>{into}</strong>, which everyone trying changes uses. It isn't released to the
          base WMS.
        </p>
        {testsCount === 'PASSED' && <p className="builder__tests-ok">The regression tests passed on this change.</p>}
        {testsCount === 'FAILED' && (
          <p className="builder__tests-bad">The regression tests found something broken. Accepting puts it into {into} anyway.</p>
        )}
        {testsCount === null && (
          <p>
            <strong>Run the regression tests first?</strong> They run every server and screen test on this change, not just the
            ones the agent ran, to catch anything it broke elsewhere in the WMS. They take about 5 to 10 minutes in the
            background, and you'll get an alert when they finish. Then accept it.
          </p>
        )}
        <div className="button-row">
          <button type="button" className="button" onClick={() => setConfirming(false)} disabled={accepting}>
            Cancel
          </button>
          {testsCount === null && (
            <button
              type="button"
              className="button button--primary"
              disabled={accepting}
              onClick={async () => {
                setAccepting(true);
                await onRegression();
                setAccepting(false);
                setConfirming(false);
              }}
            >
              <FlaskConical size={16} aria-hidden="true" />
              Run regression tests
            </button>
          )}
          <button
            type="button"
            className={testsCount === 'PASSED' ? 'button button--primary' : testsCount === 'FAILED' ? 'button button--danger' : 'button'}
            disabled={accepting}
            onClick={async () => {
              setAccepting(true);
              await onAccept();
              setAccepting(false);
              setConfirming(false);
            }}
          >
            {accepting
              ? 'Accepting…'
              : testsCount === 'PASSED'
                ? 'Accept change'
                : testsCount === 'FAILED'
                  ? 'Accept anyway'
                  : 'Accept without them'}
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="button-row">
      <button type="button" className="button button--danger-quiet" onClick={() => setDiscarding(true)}>
        <Archive size={16} aria-hidden="true" />
        Discard
      </button>
      {detail.change.planning ? null : status?.previews && !detail.preview && (
        <button type="button" className="button" onClick={onPreview} disabled={busy || nothing}>
          <Play size={16} aria-hidden="true" />
          Preview
        </button>
      )}
      {!detail.change.planning && <button
        type="button"
        className="button button--primary"
        onClick={() => setConfirming(true)}
        disabled={busy || nothing || acceptedAsIs || testing}
        title={
          nothing
            ? 'The agent hasn’t changed anything yet'
            : acceptedAsIs
              ? 'Already accepted as it is'
              : testing
                ? 'Wait for the regression tests to finish'
                : undefined
        }
      >
        <CheckCircle2 size={16} aria-hidden="true" />
        {detail.accepted && !acceptedAsIs ? 'Accept again' : 'Accept'}
      </button>}
    </div>
  );
}

/** How many failing tests, and how much of what they printed, go with the request: a message holds 20,000 characters. */
const FAILURES_NAMED = 25;
const OUTPUT_SENT = 6000;
const LONGEST_LINE = 300;

/** The end of what the tests printed, short enough to send, with each line cut short. */
function shortOutput(output: string): string {
  const lines = output.split('\n').map((line) => (line.length > LONGEST_LINE ? `${line.slice(0, LONGEST_LINE)} …` : line));
  const kept: string[] = [];
  let size = 0;
  for (let i = lines.length - 1; i >= 0 && size + lines[i].length + 1 <= OUTPUT_SENT; i--) {
    kept.unshift(lines[i]);
    size += lines[i].length + 1;
  }
  return kept.join('\n');
}

/** What the agent is asked when the regression tests found something broken. */
function fixRequest(tests: Regression): string {
  const parts: string[] = [];
  for (const [name, part] of [
    ['server', tests.server],
    ['screen', tests.screens],
  ] as const) {
    if (part && part.failed > 0) {
      const named = part.failures.slice(0, FAILURES_NAMED).join('; ');
      const more = part.failures.length > FAILURES_NAMED ? `; and ${part.failures.length - FAILURES_NAMED} more` : '';
      parts.push(`${part.failed} ${name} test${part.failed === 1 ? '' : 's'} failed: ${named ? named + more : 'see the test run'}.`);
      if (part.output) parts.push(shortOutput(part.output));
    }
  }
  return (
    'The regression tests found something broken. Find out why and fix it, then run the server and screen checks in full ' +
    'to make sure everything passes.\n\n' +
    parts.join('\n\n')
  );
}

function plural(n: number, one: string): string {
  return `${n} ${one}${n === 1 ? '' : 's'}`;
}

/** The regression tests on the change: running, passed, or what broke, with what to do next. */
function RegressionPanel({
  detail,
  onRun,
  onFix,
  error,
}: {
  detail: ChangeDetail;
  onRun: () => void;
  onFix: () => void;
  error: string | null;
}) {
  const tests = detail.regression!;
  const busy = detail.change.working;
  const accepted = detail.change.status === 'ACCEPTED';
  const parts = [
    ['Server', tests.server],
    ['Screens', tests.screens],
  ] as const;
  const counted = parts.filter(([, p]) => p !== null);
  const at = (when: string | null) => (when ? new Date(when).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : '');
  return (
    <section className={`regression regression--${tests.state.toLowerCase()}`} aria-label="Regression tests">
      {tests.state === 'RUNNING' && (
        <p role="status">
          <span className="builder__dot" aria-hidden="true" /> The regression tests are running on this change: every server and
          screen test. {tests.startedBy} started them at {at(tests.startedAt)}. They take about 5 to 10 minutes; you can leave this
          page, and you'll get an alert when they finish.
        </p>
      )}
      {tests.state === 'PASSED' && (
        <p>
          <FlaskConical size={16} aria-hidden="true" /> The regression tests passed at {at(tests.finishedAt)}:{' '}
          {counted.map(([name, p]) => `${name.toLowerCase()} ${plural(p!.passed, 'check')}`).join(' and ')}.
        </p>
      )}
      {tests.state === 'FAILED' && (
        <>
          <p>
            <ShieldAlert size={16} aria-hidden="true" /> The regression tests found something broken at {at(tests.finishedAt)}.
          </p>
          <ul className="regression__parts">
            {counted.map(([name, p]) => (
              <li key={name}>
                <strong>{name}:</strong> {plural(p!.passed, 'check')} passed
                {p!.failed > 0 && (
                  <>
                    , {p!.failed} failed
                    {p!.failures.length > 0 &&
                      (detail.developer ? (
                        <ul className="regression__failures">
                          {p!.failures.map((f) => (
                            <li key={f}>
                              <code>{f}</code>
                            </li>
                          ))}
                        </ul>
                      ) : (
                        <> in {p!.failures.join(', ')}</>
                      ))}
                  </>
                )}
                {detail.developer && p!.output && (
                  <details>
                    <summary>What the tests printed</summary>
                    <pre className="step__output">{p!.output}</pre>
                  </details>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      {tests.state === 'STOPPED' && <p>The regression tests didn't finish: the App Builder stopped while they ran.</p>}
      {tests.state !== 'RUNNING' && !tests.upToDate && !accepted && (
        <p className="builder__stale">The change has changed since they ran, so this is for the change as it was.</p>
      )}
      {tests.state !== 'RUNNING' && !accepted && (
        <div className="button-row">
          {tests.state === 'FAILED' && tests.upToDate && (
            <button type="button" className="button button--primary" onClick={onFix} disabled={busy}>
              <Hammer size={16} aria-hidden="true" />
              Ask the agent to fix it
            </button>
          )}
          <button type="button" className="button" onClick={onRun} disabled={busy}>
            <FlaskConical size={16} aria-hidden="true" />
            Run them again
          </button>
        </div>
      )}
      {error && (
        <p className="form__error" role="alert">
          {error}
        </p>
      )}
    </section>
  );
}

function AcceptedNote({ detail }: { detail: ChangeDetail }) {
  const accepted = detail.accepted!;
  return (
    <p className={accepted.upToDate ? 'notice-info' : 'notice-info builder__stale'} role="status">
      {detail.change.status === 'ACCEPTED'
        ? `Accepted into ${accepted.into} by ${accepted.by} on ${new Date(accepted.at).toLocaleString()}. This change request is done, so it can only be read: what was asked, the plan and what the agent did are below. Start a new change request for anything else.`
        : accepted.upToDate
        ? `Accepted into ${accepted.into} by ${accepted.by} on ${new Date(accepted.at).toLocaleString()}.`
        : `Changed since ${accepted.by} accepted it on ${new Date(accepted.at).toLocaleString()}. Accept it again to put the changes into ${accepted.into}.`}
    </p>
  );
}

function PreviewPanel({
  detail,
  onRestart,
  onStop,
}: {
  detail: ChangeDetail;
  onRestart: (keepData: boolean) => void;
  onStop: () => void;
}) {
  const preview = detail.preview!;
  const busy = detail.change.working;
  const copied = preview.data === 'COPY';
  return (
    <section className={`preview preview--${preview.state.toLowerCase()}`} aria-label="Preview">
      {preview.state === 'STARTING' && (
        <p role="status">
          <span className="builder__dot" aria-hidden="true" /> Starting the preview: {preview.step ?? 'getting ready'}… This takes
          a minute or two.
        </p>
      )}
      {preview.state === 'RUNNING' && (
        <p>
          {copied
            ? `The preview is running on a copy of the WMS's data, taken at ${
                preview.copiedAt ? new Date(preview.copiedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : 'its start'
              }:`
            : "The preview is running with the demo warehouse, because this WMS's data can't be copied here:"}{' '}
          <a href={preview.url ?? undefined} target="_blank" rel="noreferrer">
            {where(preview.url)} <ExternalLink size={14} aria-hidden="true" />
          </a>
          {!preview.upToDate && (
            <span className="builder__stale"> It shows the change as it was; restart it to see the latest.</span>
          )}
        </p>
      )}
      {preview.state === 'RUNNING' && preview.signIn && <PreviewSignIn signIn={preview.signIn} />}
      {preview.state === 'RUNNING' && (
        <p className="muted preview__test-data">
          <Database size={14} aria-hidden="true" /> Need more data to try it? Open the preview and use <strong>Make test data</strong>{' '}
          at the bottom right of its screens. It's made in the preview only, never in the WMS.
        </p>
      )}
      {preview.state === 'FAILED' && (
        <div role="alert">
          <p>The preview couldn't start.</p>
          {preview.problem && (detail.developer ? <pre className="step__output">{preview.problem}</pre> : <p>{preview.problem}</p>)}
        </div>
      )}
      <div className="button-row">
        {preview.state !== 'STARTING' && (
          <button type="button" className="button" onClick={() => onRestart(false)} disabled={busy}>
            <Play size={14} aria-hidden="true" />
            {preview.state === 'FAILED' ? 'Try again' : copied ? 'Restart with fresh data' : 'Restart'}
          </button>
        )}
        {preview.state === 'RUNNING' && copied && (
          <button type="button" className="button" onClick={() => onRestart(true)} disabled={busy}>
            <Play size={14} aria-hidden="true" />
            Restart keeping its data
          </button>
        )}
        <button type="button" className="button" onClick={onStop}>
          <Square size={14} aria-hidden="true" />
          Stop preview
        </button>
      </div>
    </section>
  );
}

/** The sign-in made for the preview, so nobody has to set up an administrator in it. */
function PreviewSignIn({ signIn }: { signIn: NonNullable<NonNullable<ChangeDetail['preview']>['signIn']> }) {
  const [shown, setShown] = useState(false);
  const [copied, setCopied] = useState(false);
  if (!signIn.userCode || !signIn.password) {
    return signIn.note ? <p className="muted">{signIn.note}</p> : null;
  }
  const password = signIn.password;
  return (
    <p className="preview__signin">
      Sign in as <strong>{signIn.userCode}</strong> with password{' '}
      <code aria-label="Preview password">{shown ? password : '\u2022'.repeat(password.length)}</code>
      <button type="button" className="link-button link-button--small" onClick={() => setShown((s) => !s)}>
        {shown ? 'Hide' : 'Show'}
      </button>
      <button
        type="button"
        className="link-button link-button--small"
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(password);
            setCopied(true);
            setTimeout(() => setCopied(false), 2000);
          } catch {
            setShown(true);
          }
        }}
      >
        {copied ? 'Copied' : 'Copy'}
      </button>
      <span className="muted">This password only works in this preview.</span>
    </p>
  );
}

/** Where one of the agent's plans stands: approved, the one to approve now, or replaced by a later one. */
function planState(detail: ChangeDetail, callId: string): PlanState {
  if (detail.plan.approvedId === callId) return 'approved';
  if (detail.change.planning && detail.plan.latest === callId) return 'current';
  return 'replaced';
}

function EntryView({
  entry,
  results,
  change,
  technical,
  planState: stateOf,
  onApprovePlan,
}: {
  entry: Entry;
  results: Map<string, Extract<Block, { type: 'tool_result' }>>;
  change: ChangeSummary;
  technical: boolean;
  planState: (callId: string) => PlanState;
  /** Approves a plan; none while one can't be approved. */
  onApprovePlan: ((callId: string) => Promise<void>) | null;
}) {
  const texts = entry.blocks.filter((b): b is Extract<Block, { type: 'text' }> => b.type === 'text' && b.text.trim() !== '');
  const allCalls = entry.blocks.filter((b): b is Extract<Block, { type: 'tool_call' }> => b.type === 'tool_call');
  const asked = allCalls.find((call) => call.name === 'ask_questions');
  const reported = allCalls.find((call) => call.name === 'report_change');
  const planned = allCalls.find((call) => call.name === 'propose_plan' && results.get(call.id)?.error === false);
  const calls = allCalls.filter((call) => call !== asked && call !== reported && call !== planned);
  const pictures = entry.blocks.filter((b): b is Extract<Block, { type: 'image' }> => b.type === 'image');
  const documents = entry.blocks.filter((b): b is Extract<Block, { type: 'document' }> => b.type === 'document');
  // Answers to the agent's questions are kept as a tool result; they are what the person said.
  const answers =
    entry.role === 'PERSON' && texts.length === 0 && pictures.length === 0 && documents.length === 0
      ? entry.blocks.filter((b): b is Extract<Block, { type: 'tool_result' }> => b.type === 'tool_result')
      : [];
  return (
    <>
      {documents.length > 0 && (
        <ul className="turn__documents" aria-label="Attached documents">
          {documents.map((document, i) => (
            <li key={document.id}>
              <a className="document-chip" href={documentUrl(change.id, document.id)} download={document.name ?? undefined} title="Download the document">
                <FileText size={16} aria-hidden="true" />
                <span className="document-chip__name">{document.name ?? `Document ${i + 1}`}</span>
                {document.pages !== null && (
                  <span className="muted">
                    {document.pages} {document.pages === 1 ? 'page' : 'pages'}
                  </span>
                )}
              </a>
            </li>
          ))}
        </ul>
      )}
      {texts.map((text, i) =>
        entry.role === 'AGENT' ? (
          <RichText key={i} text={text.text} />
        ) : (
          <p key={i} className="turn__text">
            {text.text}
          </p>
        ),
      )}
      {answers.map((answer) => (
        <p key={answer.callId} className="turn__text">
          {answer.content}
        </p>
      ))}
      {pictures.length > 0 && (
        <div className="turn__pictures">
          {pictures.map((picture, i) => (
            <a key={picture.id} href={imageUrl(change.id, picture.id)} target="_blank" rel="noreferrer" title="Open the picture full size">
              <img src={imageUrl(change.id, picture.id)} alt={picture.name ?? `Picture ${i + 1}`} loading="lazy" />
            </a>
          ))}
        </div>
      )}
      {asked && <AskedQuestions call={asked} answered={results.has(asked.id)} />}
      {planned && (
        <PlanCard
          plan={readPlan(planned.input)}
          state={stateOf(planned.id)}
          title={change.title}
          number={change.number}
          technical={technical}
          onApprove={onApprovePlan ? () => onApprovePlan(planned.id) : null}
        />
      )}
      {reported && <SummaryCard report={readReport(reported.input)} title={change.title} number={change.number} />}
      {calls.length > 0 && !technical && <WorkLine calls={calls} results={results} />}
      {calls.length > 0 && technical && (
        <details className="steps">
          <summary>
            {calls.length === 1 ? stepLabel(calls[0]) : `${calls.length} steps: ${[...new Set(calls.map(stepKind))].join(', ')}`}
          </summary>
          <ul>
            {calls.map((call) => {
              const result = results.get(call.id);
              return (
                <li key={call.id} className={result?.error ? 'step step--refused' : 'step'}>
                  <span>{stepLabel(call)}</span>
                  {!result && <span className="muted"> (not done)</span>}
                  {result && (
                    <details>
                      <summary className="muted">{result.error ? 'Not done' : 'Result'}</summary>
                      <pre className="step__output">{result.content}</pre>
                    </details>
                  )}
                </li>
              );
            })}
          </ul>
        </details>
      )}
    </>
  );
}

/** What a step says it is for, in the agent's plain words. */
function purposeOf(call: Extract<Block, { type: 'tool_call' }>): string | null {
  const purpose = call.input.purpose;
  return typeof purpose === 'string' && purpose.trim() !== '' ? purpose.trim() : null;
}

/** What the agent is doing now: the purpose of its latest step. */
function currentPurpose(detail: ChangeDetail): string | null {
  for (let i = detail.entries.length - 1; i >= 0; i--) {
    const entry = detail.entries[i];
    if (entry.role !== 'AGENT') continue;
    const calls = entry.blocks.filter((b): b is Extract<Block, { type: 'tool_call' }> => b.type === 'tool_call');
    const purpose = calls.map(purposeOf).filter((p): p is string => p !== null).at(-1);
    if (purpose) return purpose;
  }
  return null;
}

/** What the agent did in a turn, in business terms: what kind of work, never on which code. */
/** How many lines of work are shown before "Show more". */
const WORK_LINES = 6;

type ToolCall = Extract<Block, { type: 'tool_call' }>;

/**
 * The conversation as shown. Outside developer mode, a run of the agent's turns in which it only worked, saying nothing,
 * is one bubble of what it did, not a bubble per step.
 */
/** What the agent puts to the person, shown as it is rather than as work. */
const SHOWN_CALLS = ['ask_questions', 'report_change', 'propose_plan'];

function turns(entries: Entry[], technical: boolean): ({ entry: Entry } | { key: string; work: ToolCall[] })[] {
  const out: ({ entry: Entry } | { key: string; work: ToolCall[] })[] = [];
  for (const entry of entries) {
    if (entry.role === 'RESULTS') continue;
    const onlyWork =
      !technical &&
      entry.role === 'AGENT' &&
      entry.blocks.every(
        (b) => (b.type === 'text' && b.text.trim() === '') || (b.type === 'tool_call' && !SHOWN_CALLS.includes(b.name)),
      );
    const calls = entry.blocks.filter((b): b is ToolCall => b.type === 'tool_call');
    const last = out.at(-1);
    if (onlyWork && calls.length > 0) {
      if (last && 'work' in last) last.work.push(...calls);
      else out.push({ key: `work-${entry.seq}`, work: [...calls] });
    } else {
      out.push({ entry });
    }
  }
  return out;
}

const LOOKING = ['list_files', 'read_file', 'search_code'];
const CHANGING = ['write_file', 'edit_file'];

function listed(things: string[]): string {
  return things.length <= 1 ? (things[0] ?? '') : `${things.slice(0, -1).join(', ')} and ${things[things.length - 1]}`;
}

/**
 * What the agent did, in business terms: each step as the agent described it, or else what kind of work it was and in
 * which part of the WMS, never on which code.
 */
export function WorkLine({ calls, results }: { calls: ToolCall[]; results: Map<string, Extract<Block, { type: 'tool_result' }>> }) {
  const [all, setAll] = useState(false);
  const lines: string[] = [];
  const looked: string[] = [];
  const changed: string[] = [];
  let lookedAt = -1;
  let changedAt = -1;
  for (const call of calls) {
    const purpose = purposeOf(call);
    const area = typeof call.input.area === 'string' ? call.input.area : null;
    if (purpose) {
      if (!lines.includes(purpose)) lines.push(purpose);
    } else if (LOOKING.includes(call.name)) {
      if (lookedAt < 0) lookedAt = lines.push('') - 1;
      if (area && !looked.includes(area)) looked.push(area);
    } else if (CHANGING.includes(call.name)) {
      if (changedAt < 0) changedAt = lines.push('') - 1;
      if (area && !changed.includes(area)) changed.push(area);
    }
  }
  // Steps from before the agent said what each was for: what kind of work, and where.
  if (lookedAt >= 0) lines[lookedAt] = looked.length > 0 ? `Looked at ${listed(looked)}` : 'Looked through the WMS';
  if (changedAt >= 0) lines[changedAt] = changed.length > 0 ? `Changed ${listed(changed)}` : 'Made changes';

  const checks = calls.filter((c) => c.name === 'run_checks');
  const checked =
    checks.length === 0
      ? null
      : checks.every((c) => {
          const result = results.get(c.id);
          return result && !result.error && (result.content === 'passed' || result.content.startsWith('Passed'));
        });
  if (lines.length === 0 && checked === null) lines.push('Worked on the change');
  const shown = all ? lines : lines.slice(0, WORK_LINES);

  return (
    <ul className="work-line work-line--steps">
      {shown.map((line) => (
        <li key={line}>
          <Hammer size={14} aria-hidden="true" />
          <span>{line}</span>
        </li>
      ))}
      {lines.length > shown.length && (
        <li>
          <button type="button" className="link-button link-button--small" onClick={() => setAll(true)}>
            Show {lines.length - shown.length} more
          </button>
        </li>
      )}
      {checked !== null && (
        <li className={checked ? 'work-line__passed' : 'work-line__failed'}>
          {checked ? 'The checks passed.' : 'The checks found something to fix.'}
        </li>
      )}
    </ul>
  );
}

/** The questions the agent asked, as they were put to the person. */
function AskedQuestions({ call, answered }: { call: Extract<Block, { type: 'tool_call' }>; answered: boolean }) {
  const questions = Array.isArray(call.input.questions) ? (call.input.questions as { question?: unknown }[]) : [];
  return (
    <div className="asked">
      <p className="asked__head">
        <MessageCircleQuestion size={16} aria-hidden="true" />
        {answered ? 'Asked you' : 'Questions for you'}
      </p>
      <ol>
        {questions.map((q, i) => (
          <li key={i}>{String(q.question ?? '')}</li>
        ))}
      </ol>
    </div>
  );
}

const KINDS: Record<string, string> = {
  list_files: 'looked around',
  read_file: 'read',
  search_code: 'searched',
  write_file: 'wrote',
  edit_file: 'changed',
  run_checks: 'ran checks',
};

function stepKind(call: Extract<Block, { type: 'tool_call' }>): string {
  return KINDS[call.name] ?? call.name;
}

/** A step in plain words, with what it was about for those who want to look closer. */
export function stepLabel(call: Extract<Block, { type: 'tool_call' }>): string {
  const input = call.input;
  const path = typeof input.path === 'string' ? input.path : '';
  switch (call.name) {
    case 'list_files':
      return path ? `Looked at what is in ${path}` : 'Looked at what is in the WMS';
    case 'read_file':
      return `Read ${path}`;
    case 'search_code':
      return `Searched for "${String(input.pattern ?? '')}"${path ? ` in ${path}` : ''}`;
    case 'write_file':
      return `Wrote ${path}`;
    case 'edit_file':
      return `Changed ${path}`;
    case 'run_checks':
      return `Ran the ${input.which === 'frontend' ? 'screen' : 'server'} checks${input.only ? ` (${String(input.only)})` : ''}`;
    default:
      return call.name;
  }
}

/** Where a preview is, as shown: its web address, without the signed part of the link that lets people in. */
function where(url: string | null): string {
  if (!url) return '';
  try {
    return new URL(url).origin;
  } catch {
    return url;
  }
}

function Composer({
  label,
  placeholder,
  busy,
  disabled = false,
  wordsNeeded = false,
  onSend,
}: {
  label: string;
  placeholder: string;
  busy: boolean;
  disabled?: boolean;
  /** Pictures can't be sent on their own: a new change request starts from words or a document. */
  wordsNeeded?: boolean;
  onSend: (text: string, pictures: Picture[], documents: Attachment[]) => Promise<boolean | void>;
}) {
  const [text, setText] = useState('');
  const [pictures, setPictures] = useState<Attached[]>([]);
  const [documents, setDocuments] = useState<Opened[]>([]);
  const [problem, setProblem] = useState<string | null>(null);
  const [dropping, setDropping] = useState(false);
  const chooser = useRef<HTMLInputElement>(null);
  const documentChooser = useRef<HTMLInputElement>(null);
  const ready = text.trim() !== '' || documents.length > 0 || (!wordsNeeded && pictures.length > 0);

  const addDocuments = async (files: File[]) => {
    setProblem(null);
    if (files.length === 0) return;
    if (documents.length + files.length > DOCUMENTS_AT_A_TIME) {
      setProblem(`Attach at most ${DOCUMENTS_AT_A_TIME} documents at a time.`);
      return;
    }
    try {
      const added = await Promise.all(files.map(openDocument));
      setDocuments((now) => [...now, ...added].slice(0, DOCUMENTS_AT_A_TIME));
    } catch (e) {
      setProblem(e instanceof Error ? e.message : String(e));
    }
  };

  // Files dropped on the box: pictures as pictures, anything else as documents, which says what it can't read.
  const drop = (event: DragEvent<HTMLFormElement>) => {
    event.preventDefault();
    setDropping(false);
    if (disabled || busy) return;
    const files = Array.from(event.dataTransfer?.files ?? []);
    const images = files.filter((f) => PICTURE_TYPES.includes(f.type));
    const others = files.filter((f) => !PICTURE_TYPES.includes(f.type));
    if (images.length > 0) void add(images);
    if (others.length > 0) void addDocuments(others);
  };

  const add = async (files: File[]) => {
    setProblem(null);
    if (files.length === 0) return;
    if (pictures.length + files.length > PICTURES_AT_A_TIME) {
      setProblem(`Add at most ${PICTURES_AT_A_TIME} pictures at a time.`);
      return;
    }
    try {
      const added = await Promise.all(files.map(attach));
      setPictures((now) => [...now, ...added].slice(0, PICTURES_AT_A_TIME));
    } catch (e) {
      setProblem(e instanceof Error ? e.message : String(e));
    }
  };

  const submit = async (event?: FormEvent) => {
    event?.preventDefault();
    if (!ready || busy || disabled) return;
    const sent = await onSend(text.trim(), pictures, documents);
    if (sent !== false) {
      setText('');
      setPictures([]);
      setDocuments([]);
      setProblem(null);
    }
  };

  const keys = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      void submit();
    }
  };

  // A screenshot pasted into the box is added as a picture.
  const paste = (event: ClipboardEvent<HTMLTextAreaElement>) => {
    const files = Array.from(event.clipboardData?.files ?? []).filter((f) => f.type.startsWith('image/'));
    if (files.length === 0) return;
    event.preventDefault();
    void add(files);
  };

  return (
    <form
      className={dropping ? 'composer composer--dropping' : 'composer'}
      onSubmit={submit}
      onDragOver={(event) => {
        if (!event.dataTransfer?.types?.includes('Files')) return;
        event.preventDefault();
        setDropping(true);
      }}
      onDragLeave={() => setDropping(false)}
      onDrop={drop}
    >
      <textarea
        aria-label={label}
        placeholder={placeholder}
        value={text}
        rows={4}
        disabled={disabled}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={keys}
        onPaste={paste}
      />
      {pictures.length > 0 && (
        <ul className="composer__pictures" aria-label="Pictures to send">
          {pictures.map((picture, i) => (
            <li key={i}>
              <img src={picture.url} alt={picture.name ?? `Picture ${i + 1}`} />
              <button
                type="button"
                className="icon-button composer__remove"
                aria-label={`Remove ${picture.name ?? `picture ${i + 1}`}`}
                onClick={() => setPictures((now) => now.filter((_, at) => at !== i))}
              >
                <X size={14} aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}
      {documents.length > 0 && (
        <ul className="composer__documents" aria-label="Documents to send">
          {documents.map((document, i) => (
            <li key={i} className="document-chip">
              <FileText size={16} aria-hidden="true" />
              <span className="document-chip__name">{document.name ?? `Document ${i + 1}`}</span>
              <span className="muted">{sizeOf(document.size)}</span>
              <button
                type="button"
                className="icon-button"
                aria-label={`Remove ${document.name ?? `document ${i + 1}`}`}
                onClick={() => setDocuments((now) => now.filter((_, at) => at !== i))}
              >
                <X size={14} aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}
      {problem && <p className="form__error">{problem}</p>}
      <div className="composer__bar">
        <span className="composer__extras">
          <input
            ref={chooser}
            type="file"
            accept={PICTURE_TYPES.join(',')}
            multiple
            hidden
            aria-label="Pictures to add"
            onChange={(e) => {
              void add(Array.from(e.target.files ?? []));
              e.target.value = '';
            }}
          />
          <button
            type="button"
            className="button button--quiet"
            onClick={() => chooser.current?.click()}
            disabled={disabled || busy || pictures.length >= PICTURES_AT_A_TIME}
          >
            <ImagePlus size={16} aria-hidden="true" />
            Add picture
          </button>
          <input
            ref={documentChooser}
            type="file"
            accept={DOCUMENT_TYPES.join(',')}
            multiple
            hidden
            aria-label="Documents to attach"
            onChange={(e) => {
              void addDocuments(Array.from(e.target.files ?? []));
              e.target.value = '';
            }}
          />
          <button
            type="button"
            className="button button--quiet"
            onClick={() => documentChooser.current?.click()}
            disabled={disabled || busy || documents.length >= DOCUMENTS_AT_A_TIME}
            title="A PDF, Word document or text file, like a requirements document"
          >
            <Paperclip size={16} aria-hidden="true" />
            Attach document
          </button>
          <span className="muted">Paste a screenshot or drop a file, or Ctrl+Enter to send</span>
        </span>
        <button type="submit" className="button button--primary" disabled={busy || disabled || !ready}>
          <Send size={16} aria-hidden="true" />
          {busy ? 'Sending…' : 'Send'}
        </button>
      </div>
    </form>
  );
}
