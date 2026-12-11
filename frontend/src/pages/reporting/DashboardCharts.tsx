import { useId, useState } from 'react';
import type { Chart, Point } from '../../api/dashboards';

const NUMBER = new Intl.NumberFormat('en-US');

export function formatNumber(value: number): string {
  return NUMBER.format(value);
}

/** A value with its unit, like "340 units" or "94%"; a dash when there is none. */
export function formatValue(value: number | null, unit: string): string {
  if (value === null) return '—';
  return unit === '%' ? `${formatNumber(value)}%` : `${formatNumber(value)} ${unit}`;
}

/** The axis of a percentage chart: always the whole way from 0 to 100. */
const PERCENT_TICKS = [0, 25, 50, 75, 100];

/** Round tick values for an axis up to {@code max}: 0 and two or three steps of 1, 2 or 5 times a power of ten. */
export function ticks(max: number): number[] {
  if (max <= 0) return [0, 1];
  const rough = max / 3;
  const power = 10 ** Math.floor(Math.log10(rough));
  const step = [1, 2, 5, 10].map((m) => m * power).find((s) => s >= rough) ?? 10 * power;
  const top = Math.ceil(max / step) * step;
  const out: number[] = [];
  for (let v = 0; v <= top + step / 2; v += step) out.push(Math.round(v));
  return out;
}

/** A tooltip for the mark under the pointer, or the one focused from the keyboard. */
function Tip({ point, unit, x, y }: { point: Point; unit: string; x: number; y: number }) {
  return (
    <div className="viz-tip" role="status" style={{ left: `${x}%`, top: `${y}%` }}>
      <span className="viz-tip__label">{point.day ? longDay(point.day) : point.label}</span>
      <span className="viz-tip__value">{point.value === null && point.note ? point.note : formatValue(point.value, unit)}</span>
      {point.value !== null && point.note && <span className="viz-tip__label">{point.note}</span>}
    </div>
  );
}

function longDay(day: string): string {
  return new Date(`${day}T00:00:00`).toLocaleDateString('en-US', { weekday: 'short', day: 'numeric', month: 'short' });
}

/** The chart's values as a table, for screen readers and for reading exact figures. */
function ChartTable({ chart }: { chart: Chart }) {
  const notes = chart.points.some((p) => p.note);
  return (
    <table className="table table--compact viz-table">
      <caption className="visually-hidden">{chart.title}</caption>
      <thead>
        <tr>
          <th scope="col">{chart.kind === 'BARS' ? 'What' : 'Day'}</th>
          <th scope="col" className="num">
            {chart.unit === '%' ? 'Percent' : chart.unit.charAt(0).toUpperCase() + chart.unit.slice(1)}
          </th>
          {notes && <th scope="col">Detail</th>}
        </tr>
      </thead>
      <tbody>
        {chart.points.map((p) => (
          <tr key={p.day ?? p.label}>
            <th scope="row">{p.day ? longDay(p.day) : p.label}</th>
            <td className="num">{chart.unit === '%' ? formatValue(p.value, '%') : p.value === null ? '—' : formatNumber(p.value)}</td>
            {notes && <td className="muted">{p.note ?? ''}</td>}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** A chart in its card: title, the chart or its table, and the switch between them. */
export function ChartCard({ chart }: { chart: Chart }) {
  const [asTable, setAsTable] = useState(false);
  const empty =
    chart.kind === 'PERCENT_DAYS' ? chart.points.every((p) => p.value === null) : chart.points.reduce((sum, p) => sum + (p.value ?? 0), 0) === 0;
  return (
    <section className="dash-card viz" aria-label={chart.title}>
      <header className="dash-card__head">
        <h3>{chart.title}</h3>
        <button type="button" className="link-button link-button--small" onClick={() => setAsTable((t) => !t)}>
          {asTable ? 'Show chart' : 'Show table'}
        </button>
      </header>
      {asTable ? (
        <ChartTable chart={chart} />
      ) : empty ? (
        <p className="muted viz-empty">Nothing in this period.</p>
      ) : chart.kind !== 'BARS' ? (
        <DayColumns chart={chart} />
      ) : (
        <RankedBars chart={chart} />
      )}
    </section>
  );
}

const WIDTH = 560;
const HEIGHT = 200;
const PAD = { top: 12, right: 8, bottom: 26, left: 40 };

/** A column per day, one hue; today is the last column. Hover or focus a day for its figure. */
function DayColumns({ chart }: { chart: Chart }) {
  const [hover, setHover] = useState<number | null>(null);
  const titleId = useId();
  const percent = chart.kind === 'PERCENT_DAYS';
  const max = Math.max(...chart.points.map((p) => p.value ?? 0));
  const axis = percent ? PERCENT_TICKS : ticks(max);
  const show = (v: number | null) => (percent ? formatValue(v, '%') : v === null ? '—' : formatNumber(v));
  const top = axis[axis.length - 1];
  const plotW = WIDTH - PAD.left - PAD.right;
  const plotH = HEIGHT - PAD.top - PAD.bottom;
  const slot = plotW / chart.points.length;
  const barW = Math.min(24, slot * 0.6);
  const y = (v: number) => PAD.top + plotH - (v / top) * plotH;
  const point = hover === null ? null : chart.points[hover];
  // Label every day, every other day, or about a week apart, counting back from today so today always has its label.
  const every = Math.max(1, Math.ceil(chart.points.length / 8));

  return (
    <div className="viz-plot" onMouseLeave={() => setHover(null)}>
      <svg viewBox={`0 0 ${WIDTH} ${HEIGHT}`} role="img" aria-labelledby={titleId} className="viz-svg">
        <title id={titleId}>
          {chart.title}: {chart.points.map((p) => `${p.label} ${percent ? show(p.value) : p.value}`).join(', ')}
        </title>
        {axis.map((t) => (
          <g key={t}>
            <line x1={PAD.left} x2={WIDTH - PAD.right} y1={y(t)} y2={y(t)} className={t === 0 ? 'viz-baseline' : 'viz-grid'} />
            <text x={PAD.left - 6} y={y(t)} dy="0.32em" textAnchor="end" className="viz-axis">
              {show(t)}
            </text>
          </g>
        ))}
        {chart.points.map((p, i) => {
          const cx = PAD.left + slot * i + slot / 2;
          const h = p.value === null ? 0 : Math.max(0, y(0) - y(p.value));
          const r = Math.min(4, h, barW / 2);
          const x0 = cx - barW / 2;
          const yTop = y(0) - h;
          return (
            <g key={p.day ?? p.label}>
              {h > 0 && (
                <path
                  className={`viz-bar${hover === i ? ' viz-bar--hover' : ''}`}
                  d={`M${x0},${y(0)} V${yTop + r} Q${x0},${yTop} ${x0 + r},${yTop} H${x0 + barW - r} Q${x0 + barW},${yTop} ${x0 + barW},${yTop + r} V${y(0)} Z`}
                />
              )}
              {(chart.points.length - 1 - i) % (chart.points.length <= 14 ? 2 : every) === 0 && (
                <text x={cx} y={HEIGHT - 8} textAnchor="middle" className={`viz-axis${i === chart.points.length - 1 ? ' viz-axis--now' : ''}`}>
                  {p.label}
                </text>
              )}
              <rect
                x={PAD.left + slot * i}
                y={PAD.top}
                width={slot}
                height={plotH}
                className="viz-hit"
                tabIndex={0}
                aria-label={`${p.day ? longDay(p.day) : p.label}: ${
                  p.value === null && p.note ? p.note : formatValue(p.value, chart.unit)
                }${p.value !== null && p.note ? `, ${p.note}` : ''}`}
                onMouseEnter={() => setHover(i)}
                onFocus={() => setHover(i)}
                onBlur={() => setHover(null)}
              />
            </g>
          );
        })}
      </svg>
      {point && hover !== null && (
        <Tip
          point={point}
          unit={chart.unit}
          x={((PAD.left + slot * hover + slot / 2) / WIDTH) * 100}
          y={(y(point.value ?? 0) / HEIGHT) * 100}
        />
      )}
    </div>
  );
}

/** A bar per kind of thing, in the order given (stages keep their order), one hue, with its figure at the end. */
function RankedBars({ chart }: { chart: Chart }) {
  const [hover, setHover] = useState<number | null>(null);
  const max = Math.max(...chart.points.map((p) => p.value ?? 0), 1);
  return (
    <ul className="viz-bars" aria-label={chart.title}>
      {chart.points.map((p, i) => (
        <li
          key={p.label}
          className={hover === i ? 'viz-bars__row viz-bars__row--hover' : 'viz-bars__row'}
          onMouseEnter={() => setHover(i)}
          onMouseLeave={() => setHover(null)}
        >
          <span className="viz-bars__label">{p.label}</span>
          <span className="viz-bars__track" aria-hidden="true">
            {(p.value ?? 0) > 0 && <span className="viz-bars__bar" style={{ width: `${Math.max(1, ((p.value ?? 0) / max) * 100)}%` }} />}
          </span>
          <span className="viz-bars__value">{p.value === null ? '—' : formatNumber(p.value)}</span>
        </li>
      ))}
    </ul>
  );
}
