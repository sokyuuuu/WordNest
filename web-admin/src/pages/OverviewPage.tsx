import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Check, Copy, RefreshCw, Search } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { getFirebaseServices } from '../lib/firebase';
import { fetchAdminDataset, mapFirestoreErrorMessage } from '../services/adminDataService';
import { formatDateTimeVn, formatNumber, formatShortUid } from '../lib/format';
import { StatusPill } from '../components/StatusPill';
import { EmptyState, ErrorBanner, LoadingSkeletonGrid } from '../components/EmptyState';
import type { AdminDataset } from '../types/models';

type SortKey = 'lastSynced' | 'wordsDesc' | 'decksDesc' | 'emailAsc';

export function OverviewPage() {
  const { session } = useAuth();
  const navigate = useNavigate();
  const [data, setData] = useState<AdminDataset | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [sortBy, setSortBy] = useState<SortKey>('lastSynced');
  const [copiedUid, setCopiedUid] = useState<string | null>(null);

  const loadData = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const db = getFirebaseServices()?.db ?? null;
      const result = await fetchAdminDataset(db, Boolean(session?.isDemo));
      setData(result);
    } catch (err) {
      setError(mapFirestoreErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [session?.isDemo]);

  useEffect(() => {
    void loadData();
  }, [loadData]);

  const filteredUsers = useMemo(() => {
    if (!data) return [];
    const q = search.trim().toLowerCase();
    const list = q
      ? data.users.filter(
          (u) =>
            u.uid.toLowerCase().includes(q) ||
            (u.email ?? '').toLowerCase().includes(q) ||
            (u.displayName ?? '').toLowerCase().includes(q),
        )
      : [...data.users];

    list.sort((a, b) => {
      if (sortBy === 'wordsDesc') return b.wordCount - a.wordCount;
      if (sortBy === 'decksDesc') return b.deckCount - a.deckCount;
      if (sortBy === 'emailAsc') {
        return (a.email ?? 'zzz').localeCompare(b.email ?? 'zzz');
      }
      const ta = a.lastSyncedAt ? Date.parse(a.lastSyncedAt) : -1;
      const tb = b.lastSyncedAt ? Date.parse(b.lastSyncedAt) : -1;
      return tb - ta;
    });

    return list;
  }, [data, search, sortBy]);

  const statusMetrics = useMemo(() => {
    const total = data?.stats.totalWords ?? 0;
    const egg = data?.stats.statusCounts.egg ?? 0;
    const chick = data?.stats.statusCounts.chick ?? 0;
    const bird = data?.stats.statusCounts.bird ?? 0;
    const pct = (val: number) => (total > 0 ? Math.round((val / total) * 1000) / 10 : 0);
    return {
      total,
      egg,
      chick,
      bird,
      eggPct: pct(egg),
      chickPct: pct(chick),
      birdPct: pct(bird),
    };
  }, [data]);

  function handleCopyUid(uid: string) {
    navigator.clipboard?.writeText(uid).catch(() => {});
    setCopiedUid(uid);
    window.setTimeout(() => setCopiedUid((prev) => (prev === uid ? null : prev)), 1600);
  }

  return (
    <>
      <div className="top-bar">
        <h1 className="page-title">Tổng quan</h1>
        <div className="fl">
          <span className="chip">Chỉ xem · không ghi dữ liệu</span>
          <span className="chip">Admin · {session?.email ?? '—'}</span>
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

      {session?.isDemo && (
        <div className="banner info">
          <span>
            Đang hiển thị <strong>dữ liệu mẫu (DEV)</strong> gồm người dùng có profile, người dùng
            chưa có profile, document schema cũ (<code className="mono">name</code>/
            <code className="mono">Timestamp</code>) và lọc bỏ document rác/đã xóa mềm.
          </span>
        </div>
      )}

      {error && <ErrorBanner message={error} onRetry={() => void loadData()} />}

      {loading && !data ? (
        <LoadingSkeletonGrid cards={3} />
      ) : data ? (
        <>
          <div className="kpi-grid">
            <div className="card">
              <div className="lbl">Người dùng</div>
              <div className="num">{formatNumber(data.stats.totalUsers)}</div>
              <div className="num-sub">
                {formatNumber(data.users.filter((u) => !u.hasProfile).length)} chưa có profile
              </div>
            </div>
            <div className="card">
              <div className="lbl">Tổ (chưa xóa)</div>
              <div className="num">{formatNumber(data.stats.totalDecks)}</div>
              {data.stats.skippedJunkDecks > 0 && (
                <div className="num-sub">
                  Đã bỏ qua {formatNumber(data.stats.skippedJunkDecks)} document rác
                </div>
              )}
            </div>
            <div className="card">
              <div className="lbl">Từ (chưa xóa)</div>
              <div className="num">{formatNumber(data.stats.totalWords)}</div>
              {data.stats.skippedJunkWords > 0 && (
                <div className="num-sub">
                  Đã bỏ qua {formatNumber(data.stats.skippedJunkWords)} từ lỗi
                </div>
              )}
            </div>
          </div>

          <div className="card">
            <div className="top-bar">
              <div className="lbl" style={{ fontWeight: 600, color: 'var(--wn-text)' }}>
                Số từ theo trạng thái học
              </div>
              <div className="lbl">Cập nhật lúc {formatDateTimeVn(data.fetchedAt)}</div>
            </div>

            <div className="status-bar" aria-label="Biểu đồ tỷ lệ trạng thái học của từ">
              {statusMetrics.total > 0 && (
                <>
                  <div
                    className="status-bar-seg"
                    style={{ width: `${statusMetrics.eggPct}%`, background: 'var(--wn-egg-bar)' }}
                    title={`Trứng: ${formatNumber(statusMetrics.egg)} (${statusMetrics.eggPct}%)`}
                  />
                  <div
                    className="status-bar-seg"
                    style={{ width: `${statusMetrics.chickPct}%`, background: 'var(--wn-chick-bar)' }}
                    title={`Chim non: ${formatNumber(statusMetrics.chick)} (${statusMetrics.chickPct}%)`}
                  />
                  <div
                    className="status-bar-seg"
                    style={{ width: `${statusMetrics.birdPct}%`, background: 'var(--wn-bird-bar)' }}
                    title={`Chim bay: ${formatNumber(statusMetrics.bird)} (${statusMetrics.birdPct}%)`}
                  />
                </>
              )}
            </div>

            <div className="fl">
              <StatusPill
                status="egg"
                count={`${formatNumber(statusMetrics.egg)}${statusMetrics.total > 0 ? ` (${statusMetrics.eggPct}%)` : ''}`}
              />
              <StatusPill
                status="chick"
                count={`${formatNumber(statusMetrics.chick)}${statusMetrics.total > 0 ? ` (${statusMetrics.chickPct}%)` : ''}`}
              />
              <StatusPill
                status="bird"
                count={`${formatNumber(statusMetrics.bird)}${statusMetrics.total > 0 ? ` (${statusMetrics.birdPct}%)` : ''}`}
              />
            </div>
          </div>

          <div className="card">
            <div className="top-bar" style={{ marginBottom: 12 }}>
              <strong>Danh sách người dùng</strong>
              <div className="fl">
                <label htmlFor="overview-search" className="lbl" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <Search size={14} />
                  Tìm
                </label>
                <input
                  id="overview-search"
                  className="inp"
                  placeholder="Email hoặc uid"
                  style={{ width: 240 }}
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                />
                <select
                  aria-label="Sắp xếp danh sách người dùng"
                  className="sel"
                  value={sortBy}
                  onChange={(e) => setSortBy(e.target.value as SortKey)}
                >
                  <option value="lastSynced">Sắp xếp: đồng bộ gần nhất</option>
                  <option value="wordsDesc">Sắp xếp: nhiều từ nhất</option>
                  <option value="decksDesc">Sắp xếp: nhiều Tổ nhất</option>
                  <option value="emailAsc">Sắp xếp: Email A–Z</option>
                </select>
              </div>
            </div>

            {filteredUsers.length === 0 ? (
              <EmptyState
                title="Không tìm thấy người dùng phù hợp"
                description={
                  search
                    ? 'Thử xóa từ khóa tìm kiếm hoặc nhập phần khác của email / UID.'
                    : 'Chưa có dữ liệu đồng bộ nào trên Firestore. Dữ liệu sẽ xuất hiện sau khi người dùng đăng nhập và đồng bộ trên app.'
                }
              />
            ) : (
              <div className="table-scroll">
                <table className="tbl">
                  <thead>
                    <tr>
                      <th>Email</th>
                      <th>UID</th>
                      <th>Số Tổ</th>
                      <th>Số từ</th>
                      <th>Đồng bộ gần nhất</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {filteredUsers.map((user) => (
                      <tr
                        key={user.uid}
                        className="clickable-row"
                        onClick={() => navigate(`/users/${encodeURIComponent(user.uid)}`)}
                      >
                        <td>
                          {user.email ? (
                            <span>{user.email}</span>
                          ) : (
                            <span className="muted-text">[chưa có profile]</span>
                          )}
                        </td>
                        <td onClick={(e) => e.stopPropagation()}>
                          <div className="fl" style={{ gap: 6, flexWrap: 'nowrap' }}>
                            <span className="mono" title={user.uid}>
                              {formatShortUid(user.uid)}
                            </span>
                            <button
                              type="button"
                              className="icon-btn"
                              title="Sao chép UID đầy đủ"
                              aria-label={`Sao chép UID ${user.uid}`}
                              onClick={() => handleCopyUid(user.uid)}
                            >
                              {copiedUid === user.uid ? <Check size={14} /> : <Copy size={14} />}
                            </button>
                          </div>
                        </td>
                        <td>{formatNumber(user.deckCount)}</td>
                        <td>{formatNumber(user.wordCount)}</td>
                        <td>{formatDateTimeVn(user.lastSyncedAt)}</td>
                        <td onClick={(e) => e.stopPropagation()}>
                          <Link to={`/users/${encodeURIComponent(user.uid)}`}>Xem chi tiết</Link>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </>
      ) : null}
    </>
  );
}
