import { useCallback, useEffect, useState } from 'react';
import { Lock, RefreshCw } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { getFirebaseServices } from '../lib/firebase';
import { fetchAiProxyDashboard } from '../services/adminDataService';
import { formatNumber, formatShortUid, formatTimeOnlyVn } from '../lib/format';
import { EmptyState, LoadingSkeletonGrid } from '../components/EmptyState';
import type { AiProxyDashboardData } from '../types/models';

export function GeminiAiPage() {
  const { session } = useAuth();
  const [data, setData] = useState<AiProxyDashboardData | null>(null);
  const [loading, setLoading] = useState(true);

  const loadData = useCallback(async () => {
    setLoading(true);
    const db = getFirebaseServices()?.db ?? null;
    const res = await fetchAiProxyDashboard(db, Boolean(session?.isDemo));
    setData(res);
    setLoading(false);
  }, [session?.isDemo]);

  useEffect(() => {
    void loadData();
  }, [loadData]);

  function formatTokensCompact(tokens: number): string {
    if (tokens >= 1_000_000) return `${(tokens / 1_000_000).toFixed(1)}M`;
    if (tokens >= 1_000) return `${Math.round(tokens / 1_000)}K`;
    return formatNumber(tokens);
  }

  return (
    <>
      <div className="top-bar">
        <div>
          <h1 className="page-title">Backend proxy Gemini AI</h1>
          <div className="lbl" style={{ marginTop: 4 }}>
            API key chỉ nằm ở backend, không đưa vào app hay panel.
          </div>
        </div>
        <div className="fl">
          {data && (
            <span
              className={`pill ${
                data.config.status === 'active'
                  ? 'bird'
                  : data.config.status === 'disabled'
                    ? 'egg'
                    : 'muted'
              }`}
            >
              {data.config.status === 'active'
                ? 'Đang hoạt động'
                : data.config.status === 'disabled'
                  ? 'Đang tạm tắt'
                  : 'Chưa triển khai proxy'}
            </span>
          )}
          <button
            type="button"
            className="btn btn-ghost"
            onClick={() => void loadData()}
            disabled={loading}
          >
            <RefreshCw size={14} />
            Làm mới
          </button>
        </div>
      </div>

      {data?.source === 'empty-live' && (
        <div className="banner info">
          <span>
            App Android hiện đang gọi trực tiếp <strong>Firebase AI Logic</strong> (model{' '}
            <code className="mono">gemini-3.5-flash-lite</code>). Khi đội triển khai Cloud Function
            proxy và ghi thống kê vào <code className="mono">aiProxy/config</code> &amp;{' '}
            <code className="mono">aiProxyLogs</code>, số liệu sẽ tự động hiển thị tại đây.
          </span>
        </div>
      )}

      {loading && !data ? (
        <LoadingSkeletonGrid cards={4} />
      ) : data ? (
        <>
          <div className="kpi-grid">
            <div className="card">
              <div className="lbl">Yêu cầu hôm nay</div>
              <div className="num">{formatNumber(data.requestsToday)}</div>
            </div>
            <div className="card">
              <div className="lbl">Tỷ lệ lỗi</div>
              <div className="num">
                {data.errorRatePercent.toLocaleString('vi-VN', { maximumFractionDigits: 1 })}%
              </div>
            </div>
            <div className="card">
              <div className="lbl">Token hôm nay</div>
              <div className="num">{formatTokensCompact(data.tokensToday)}</div>
            </div>
            <div className="card">
              <div className="lbl">Người dùng gọi AI</div>
              <div className="num">{formatNumber(data.activeAiUsers)}</div>
            </div>
          </div>

          <div className="split-grid-1-2">
            <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              <div className="top-bar">
                <strong>Cấu hình</strong>
                <span className="chip">
                  <Lock size={12} />
                  Chỉ xem
                </span>
              </div>

              <div className="field">
                <label htmlFor="ai-model" className="lbl">
                  Model
                </label>
                <input
                  id="ai-model"
                  className="inp"
                  value={data.config.model}
                  disabled
                  readOnly
                />
              </div>

              <div className="field">
                <label htmlFor="ai-limit" className="lbl">
                  Giới hạn yêu cầu mỗi người dùng mỗi ngày
                </label>
                <input
                  id="ai-limit"
                  className="inp"
                  value={String(data.config.dailyLimitPerUser)}
                  disabled
                  readOnly
                />
              </div>

              <label
                className="fl"
                style={{ gap: 8, cursor: 'not-allowed', color: 'var(--wn-text-muted)' }}
              >
                <input type="checkbox" checked={data.config.enabled} disabled readOnly />
                <span style={{ fontSize: 14 }}>Bật proxy</span>
              </label>

              <button
                type="button"
                className="btn"
                disabled
                title="Giai đoạn đầu chỉ xem — chưa bật ghi cấu hình"
              >
                Lưu cấu hình
              </button>
            </div>

            <div className="card">
              <div className="top-bar" style={{ marginBottom: 10 }}>
                <strong>Yêu cầu gần đây</strong>
                <span className="lbl">{formatNumber(data.recentLogs.length)} bản ghi gần nhất</span>
              </div>

              {data.recentLogs.length === 0 ? (
                <EmptyState
                  title="Chưa có nhật ký yêu cầu AI"
                  description="Dữ liệu sẽ xuất hiện khi backend proxy ghi log vào collection aiProxyLogs."
                />
              ) : (
                <div className="table-scroll">
                  <table className="tbl">
                    <thead>
                      <tr>
                        <th>Thời gian</th>
                        <th>UID</th>
                        <th>Tác vụ</th>
                        <th>Token</th>
                        <th>Kết quả</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.recentLogs.map((log) => (
                        <tr key={log.id}>
                          <td className="mono">{formatTimeOnlyVn(log.timestamp)}</td>
                          <td className="mono" title={log.uid}>
                            {formatShortUid(log.uid)}
                          </td>
                          <td>{log.task}</td>
                          <td>{formatNumber(log.tokens)}</td>
                          <td>
                            {log.outcome === 'success' ? (
                              <span className="pill bird">Thành công</span>
                            ) : log.outcome === 'rate_limited' ? (
                              <span className="pill egg">Vượt giới hạn</span>
                            ) : (
                              <span className="pill danger">Lỗi</span>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </div>
        </>
      ) : null}
    </>
  );
}
