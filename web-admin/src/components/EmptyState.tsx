import type { ReactNode } from 'react';
import { Inbox } from 'lucide-react';

export { ErrorBanner } from './ErrorBanner';

export function LoadingSkeletonGrid({ cards = 3 }: { cards?: number }) {
  return (
    <>
      <div className="kpi-grid">
        {Array.from({ length: cards }).map((_, idx) => (
          <div key={idx} className="card">
            <div className="skeleton" style={{ width: 96, height: 14 }} />
            <div className="skeleton" style={{ width: 72, height: 32, marginTop: 12 }} />
          </div>
        ))}
      </div>
      <div className="card">
        <div className="skeleton" style={{ width: 180, height: 16, marginBottom: 16 }} />
        <div className="skeleton" style={{ width: '100%', height: 14, marginBottom: 12 }} />
        <div className="skeleton" style={{ width: '92%', height: 14, marginBottom: 12 }} />
        <div className="skeleton" style={{ width: '84%', height: 14 }} />
      </div>
    </>
  );
}

export function EmptyState({
  title,
  description,
  action,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <div className="empty-box">
      <Inbox size={28} strokeWidth={1.6} />
      <strong style={{ color: 'var(--wn-text)', fontSize: 15 }}>{title}</strong>
      {description && <div className="lbl">{description}</div>}
      {action && <div style={{ marginTop: 8 }}>{action}</div>}
    </div>
  );
}
