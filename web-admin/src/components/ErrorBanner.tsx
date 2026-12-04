import { AlertTriangle, RefreshCw } from 'lucide-react';

export function ErrorBanner({
  message,
  onRetry,
  retryLabel = 'Thử lại',
  retryDisabled = false,
}: {
  message: string;
  onRetry?: () => void;
  retryLabel?: string;
  retryDisabled?: boolean;
}) {
  return (
    <div className="banner error" role="alert">
      <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap' }}>
        <AlertTriangle size={18} style={{ flex: 'none', marginTop: 2 }} />
        <span>{message}</span>
      </div>
      {onRetry && (
        <button
          type="button"
          className="btn btn-ghost"
          onClick={onRetry}
          disabled={retryDisabled}
        >
          <RefreshCw size={14} />
          {retryLabel}
        </button>
      )}
    </div>
  );
}
