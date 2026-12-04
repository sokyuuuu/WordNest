import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Check, Copy, RefreshCw, Search } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { getFirebaseServices } from '../lib/firebase';
import { fetchAdminDataset, mapFirestoreErrorMessage } from '../services/adminDataService';
import { formatDateTimeVn, formatNumber, formatShortUid } from '../lib/format';
import { EmptyState, ErrorBanner, LoadingSkeletonGrid } from '../components/EmptyState';
import type { AdminDataset } from '../types/models';

type ProfileFilter = 'all' | 'hasProfile' | 'noProfile' | 'hasDue';
type SortKey = 'lastSynced' | 'wordsDesc' | 'decksDesc' | 'dueDesc';

const PAGE_SIZE = 20;

export function UsersPage() {
  const { session } = useAuth();
  const navigate = useNavigate();
  const [data, setData] = useState<AdminDataset | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState<ProfileFilter>('all');
  const [sortBy, setSortBy] = useState<SortKey>('lastSynced');
  const [page, setPage] = useState(1);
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

  const counts = useMemo(() => {
    const users = data?.users ?? [];
    return {
      all: users.length,
      hasProfile: users.filter((u) => u.hasProfile).length,
      noProfile: users.filter((u) => !u.hasProfile).length,
      hasDue: users.filter((u) => u.dueTodayCount > 0).length,
    };
  }, [data]);

  const filteredUsers = useMemo(() => {
    if (!data) return [];
    const q = search.trim().toLowerCase();
    const list = data.users.filter((u) => {
      if (filter === 'hasProfile' && !u.hasProfile) return false;
      if (filter === 'noProfile' && u.hasProfile) return false;
      if (filter === 'hasDue' && u.dueTodayCount === 0) return false;
      if (!q) return true;
      return (
        u.uid.toLowerCase().includes(q) ||
        (u.email ?? '').toLowerCase().includes(q) ||
        (u.displayName ?? '').toLowerCase().includes(q)
      );
    });

    list.sort((a, b) => {
      if (sortBy === 'wordsDesc') return b.wordCount - a.wordCount;
      if (sortBy === 'decksDesc') return b.deckCount - a.deckCount;
      if (sortBy === 'dueDesc') return b.dueTodayCount - a.dueTodayCount;
      const ta = a.lastSyncedAt ? Date.parse(a.lastSyncedAt) : -1;
      const tb = b.lastSyncedAt ? Date.parse(b.lastSyncedAt) : -1;
      return tb - ta;
    });

    return list;
  }, [data, filter, search, sortBy]);

  const totalPages = Math.max(1, Math.ceil(filteredUsers.length / PAGE_SIZE));
  const safePage = Math.min(page, totalPages);
  const pageUsers = filteredUsers.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE);

  function handleCopyUid(uid: string) {
    navigator.clipboard?.writeText(uid).catch(() => {});
    setCopiedUid(uid);
    window.setTimeout(() => setCopiedUid((prev) => (prev === uid ? null : prev)), 1600);
  }

  return (
    <>
      <div className="top-bar">
        <div>
          <h1 className="page-title">Người dùng</h1>
          <div className="lbl" style={{ marginTop: 4 }}>
            Danh sách người dùng đã đồng bộ dữ liệu lên Firestore ({formatNumber(counts.all)} tài khoản).
          </div>
        </div>
        <div className="fl">
          <span className="chip">Chỉ xem · không ghi dữ liệu</span>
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

      {error && <ErrorBanner message={error} onRetry={() => void loadData()} />}

      {loading && !data ? (
        <LoadingSkeletonGrid cards={3} />
      ) : data ? (
        <div className="card">
          <div className="top-bar" style={{ marginBottom: 14 }}>
            <div className="fl">
              <button
                type="button"
                className={filter === 'all' ? 'pill bird' : 'chip'}
                onClick={() => {
                  setFilter('all');
                  setPage(1);
                }}
              >
                Tất cả · {formatNumber(counts.all)}
              </button>
              <button
                type="button"
                className={filter === 'hasProfile' ? 'pill bird' : 'chip'}
                onClick={() => {
                  setFilter('hasProfile');
                  setPage(1);
                }}
              >
                Có profile · {formatNumber(counts.hasProfile)}
              </button>
              <button
                type="button"
                className={filter === 'noProfile' ? 'pill egg' : 'chip'}
                onClick={() => {
                  setFilter('noProfile');
                  setPage(1);
                }}
              >
                Chưa có profile · {formatNumber(counts.noProfile)}
              </button>
              <button
                type="button"
                className={filter === 'hasDue' ? 'pill chick' : 'chip'}
                onClick={() => {
                  setFilter('hasDue');
                  setPage(1);
                }}
              >
                Cần ôn hôm nay · {formatNumber(counts.hasDue)}
              </button>
            </div>

            <div className="fl">
              <label htmlFor="users-search" className="lbl" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <Search size={14} />
                Tìm
              </label>
              <input
                id="users-search"
                className="inp"
                placeholder="Email, tên hoặc uid"
                style={{ width: 240 }}
                value={search}
                onChange={(e) => {
                  setSearch(e.target.value);
                  setPage(1);
                }}
              />
              <select
                aria-label="Sắp xếp người dùng"
                className="sel"
                value={sortBy}
                onChange={(e) => setSortBy(e.target.value as SortKey)}
              >
                <option value="lastSynced">Đồng bộ gần nhất</option>
                <option value="wordsDesc">Nhiều từ nhất</option>
                <option value="decksDesc">Nhiều Tổ nhất</option>
                <option value="dueDesc">Cần ôn nhiều nhất</option>
              </select>
            </div>
          </div>

          {pageUsers.length === 0 ? (
            <EmptyState
              title="Không có người dùng nào khớp bộ lọc"
              description="Thử đổi bộ lọc trạng thái profile hoặc xóa từ khóa tìm kiếm."
            />
          ) : (
            <>
              <div className="table-scroll">
                <table className="tbl">
                  <thead>
                    <tr>
                      <th>Email / Tên</th>
                      <th>UID</th>
                      <th>Số Tổ</th>
                      <th>Số từ</th>
                      <th>Trứng / Chim non / Chim bay</th>
                      <th>Cần ôn hôm nay</th>
                      <th>Đồng bộ gần nhất</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {pageUsers.map((user) => (
                      <tr
                        key={user.uid}
                        className="clickable-row"
                        onClick={() => navigate(`/users/${encodeURIComponent(user.uid)}`)}
                      >
                        <td>
                          {user.email ? (
                            <div>
                              <div style={{ fontWeight: 500 }}>{user.email}</div>
                              {user.displayName && (
                                <div className="lbl" style={{ fontSize: 12 }}>
                                  {user.displayName}
                                </div>
                              )}
                            </div>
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
                              onClick={() => handleCopyUid(user.uid)}
                            >
                              {copiedUid === user.uid ? <Check size={14} /> : <Copy size={14} />}
                            </button>
                          </div>
                        </td>
                        <td>{formatNumber(user.deckCount)}</td>
                        <td>{formatNumber(user.wordCount)}</td>
                        <td>
                          <span className="lbl">
                            {formatNumber(user.eggCount)} / {formatNumber(user.chickCount)} /{' '}
                            {formatNumber(user.birdCount)}
                          </span>
                        </td>
                        <td>
                          {user.dueTodayCount > 0 ? (
                            <span className="pill egg">{formatNumber(user.dueTodayCount)}</span>
                          ) : (
                            <span className="muted-text">0</span>
                          )}
                        </td>
                        <td>{formatDateTimeVn(user.lastSyncedAt)}</td>
                        <td onClick={(e) => e.stopPropagation()}>
                          <Link to={`/users/${encodeURIComponent(user.uid)}`}>Xem chi tiết</Link>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              {totalPages > 1 && (
                <div className="pagination">
                  <div className="lbl">
                    Hiển thị {(safePage - 1) * PAGE_SIZE + 1}–
                    {Math.min(safePage * PAGE_SIZE, filteredUsers.length)} /{' '}
                    {formatNumber(filteredUsers.length)} người dùng
                  </div>
                  <div className="fl">
                    <button
                      type="button"
                      className="btn btn-ghost"
                      disabled={safePage <= 1}
                      onClick={() => setPage((p) => Math.max(1, p - 1))}
                    >
                      Trang trước
                    </button>
                    <span className="lbl">
                      Trang {safePage} / {totalPages}
                    </span>
                    <button
                      type="button"
                      className="btn btn-ghost"
                      disabled={safePage >= totalPages}
                      onClick={() => setPage((p) => Math.min(totalPages, p + 1))}
                    >
                      Trang sau
                    </button>
                  </div>
                </div>
              )}
            </>
          )}
        </div>
      ) : null}
    </>
  );
}
