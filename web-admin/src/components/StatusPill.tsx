import type { WordStatusKey } from '../types/models';

const STATUS_META: Record<WordStatusKey, { label: string; className: string }> = {
  egg: { label: 'Trứng', className: 'egg' },
  chick: { label: 'Chim non', className: 'chick' },
  bird: { label: 'Chim bay', className: 'bird' },
};

const UNKNOWN_STATUS_META = {
  label: 'Không xác định',
  className: 'muted',
};

function resolveStatusMeta(status: WordStatusKey | string | null | undefined) {
  if (typeof status !== 'string') return UNKNOWN_STATUS_META;
  const normalized = status.trim().toLowerCase();
  if (normalized === 'egg' || normalized === 'chick' || normalized === 'bird') {
    return STATUS_META[normalized];
  }
  return UNKNOWN_STATUS_META;
}

export function StatusPill({
  status,
  count,
}: {
  status: WordStatusKey | string | null | undefined;
  count?: string;
}) {
  const meta = resolveStatusMeta(status);
  return (
    <span className={`pill ${meta.className}`}>
      {meta.label}
      {count ? ` · ${count}` : ''}
    </span>
  );
}
