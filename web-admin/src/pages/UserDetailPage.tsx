import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { Check, Copy, RefreshCw, Search } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { getFirebaseServices } from '../lib/firebase';
import { fetchUserDetail, mapFirestoreErrorMessage } from '../services/adminDataService';
import { getLocalTodayYmd, isWordDueToday } from '../lib/normalize';
import {
  deckIconEmoji,
  formatDateTimeVn,
  formatDateVn,
  formatNumber,
  formatShortUid,
} from '../lib/format';
import { StatusPill } from '../components/StatusPill';
import { EmptyState, ErrorBanner, LoadingSkeletonGrid } from '../components/EmptyState';
import type { UserDetailData, WordStatusKey } from '../types/models';

const PAGE_SIZE = 25;
const COLLAPSED_DECK_LIMIT = 3;

export function UserDetailPage() {
  const { uid: rawUid = '' } = useParams();
  const uid = decodeURIComponent(rawUid);
  const { session } = useAuth();

  const [detail, setDetail] = useState<UserDetailData | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [selectedDeckId, setSelectedDeckId] = useState<string>('all');
  const [showAllDecks, setShowAllDecks] = useState(false);
  const [statusFilter, setStatusFilter] = useState<'all' | WordStatusKey>('all');
  const [searchTerm, setSearchTerm] = useState('');
  const [page, setPage] = useState(1);
  const [copiedUid, setCopiedUid] = useState(false);

  const todayYmd = useMemo(() => getLocalTodayYmd(), []);

  const loadDetail = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const db = getFirebaseServices()?.db ?? null;
      const result = await fetchUserDetail(db, uid, Boolean(session?.isDemo));
      setDetail(result);
    } catch (err) {
      setError(mapFirestoreErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [session?.isDemo, uid]);

  useEffect(() => {
    setSelectedDeckId('all');
    setStatusFilter('all');
    setSearchTerm('');
    setPage(1);
    void loadDetail();
  }, [loadDetail]);

  const deckWordCountMap = useMemo(() => {
    const map = new Map<string, number>();
    for (const word of detail?.words ?? []) {
      map.set(word.deckId, (map.get(word.deckId) ?? 0) + 1);
    }
    return map;
  }, [detail]);

  const deckNameMap = useMemo(() => {
    const map = new Map<string, string>();
    for (const deck of detail?.decks ?? []) {
      map.set(deck.deckId, deck.nameDeck);
    }
    return map;
  }, [detail]);

  const visibleDecks = useMemo(() => {
    const decks = detail?.decks ?? [];
    if (showAllDecks || decks.length <= COLLAPSED_DECK_LIMIT + 1) return decks;
    return decks.slice(0, COLLAPSED_DECK_LIMIT);
  }, [detail, showAllDecks]);

  const hiddenDecksCount = Math.max(0, (detail?.decks.length ?? 0) - visibleDecks.length);

  const filteredWords = useMemo(() => {
    const words = detail?.words ?? [];
    const q = searchTerm.trim().toLowerCase();
    return words.filter((w) => {
      if (selectedDeckId !== 'all' && w.deckId !== selectedDeckId) return false;
      if (statusFilter !== 'all' && w.status !== statusFilter) return false;
      if (!q) return true;
      return (
        w.term.toLowerCase().includes(q) ||
        w.meaning.toLowerCase().includes(q) ||
        (w.phonetic ?? '').toLowerCase().includes(q)
      );
    });
  }, [detail, searchTerm, selectedDeckId, statusFilter]);

  const totalPages = Math.max(1, Math.ceil(filteredWords.length / PAGE_SIZE));
  const safePage = Math.min(page, totalPages);
  const pageWords = filteredWords.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE);

  function handleCopyUid() {
    navigator.clipboard?.writeText(uid).catch(() => {});
    setCopiedUid(true);
    window.setTimeout(() => setCopiedUid(false), 1600);
  }

  return (
    <>
      <div className="top-bar">
        <div>
          <Link to="/users" style={{ fontSize: 13 }}>
            ← Danh sách người dùng
          </Link>
          <h1 className="page-title" style={{ marginTop: 6 }}>
            {detail?.summary.email ?? (loading ? 'Đang tải...' : `[chưa có profile] · ${formatShortUid(uid)}`)}
          </h1>
          <div className="fl" style={{ gap: 8, marginTop: 4 }}>
            <span className="lbl">
              UID <span className="mono" title={uid}>{formatShortUid(uid)}</span>
            </span>
            <button
              type="button"
              className="icon-btn"
              title="Sao chép UID đầy đủ"
              onClick={handleCopyUid}
            >
              {copiedUid ? <Check size={14} /> : <Copy size={14} />}
            </button>
            <span className="lbl">
              · đồng bộ gần nhất {formatDateTimeVn(detail?.summary.lastSyncedAt ?? null)}
            </span>
          </div>
        </div>

        <div className="fl">
          <span className="chip">Chỉ xem</span>
          <button
            type="button"
            className="btn btn-ghost"
            onClick={() => void loadDetail()}
            disabled={loading}
          >
            <RefreshCw size={14} />
            Làm mới
          </button>
        </div>
      </div>

      {error && <ErrorBanner message={error} onRetry={() => void loadDetail()} />}

      {loading && !detail ? (
        <LoadingSkeletonGrid cards={3} />
      ) : !detail ? (
        <div className="card">
          <EmptyState
            title="Không tìm thấy người dùng này"
            description={`Không có Tổ, từ hay hồ sơ nào ứng với UID ${uid} trên Firestore.`}
          />
        </div>
      ) : (
        <>
          <div className="kpi-grid">
            <div className="card">
              <div className="lbl">Số Tổ</div>
              <div className="num">{formatNumber(detail.summary.deckCount)}</div>
            </div>
            <div className="card">
              <div className="lbl">Số từ</div>
              <div className="num">{formatNumber(detail.summary.wordCount)}</div>
            </div>
            <div className="card">
              <div className="lbl">Cần ôn hôm nay</div>
              <div className="num">{formatNumber(detail.summary.dueTodayCount)}</div>
            </div>
          </div>

          <div className="card">
            <div className="fl" style={{ marginBottom: 12 }}>
              <strong style={{ marginRight: 6 }}>Lọc theo Tổ</strong>
              <button
                type="button"
                className={selectedDeckId === 'all' ? 'pill bird' : 'chip'}
                onClick={() => {
                  setSelectedDeckId('all');
                  setPage(1);
                }}
              >
                Tất cả · {formatNumber(detail.words.length)}
              </button>

              {visibleDecks.map((deck) => {
                const count = deckWordCountMap.get(deck.deckId) ?? 0;
                const isSelected = selectedDeckId === deck.deckId;
                return (
                  <button
                    key={deck.deckId}
                    type="button"
                    className={isSelected ? 'pill bird' : 'chip'}
                    onClick={() => {
                      setSelectedDeckId(deck.deckId);
                      setPage(1);
                    }}
                    title={deck.description ?? deck.nameDeck}
                  >
                    <span>{deckIconEmoji(deck.icon)}</span>
                    <span>
                      {deck.nameDeck} · {formatNumber(count)}
                    </span>
                  </button>
                );
              })}

              {hiddenDecksCount > 0 && (
                <button
                  type="button"
                  className="chip"
                  onClick={() => setShowAllDecks(true)}
                >
                  +{hiddenDecksCount} Tổ
                </button>
              )}

              {showAllDecks && detail.decks.length > COLLAPSED_DECK_LIMIT + 1 && (
                <button
                  type="button"
                  className="chip"
                  onClick={() => setShowAllDecks(false)}
                >
                  Thu gọn
                </button>
              )}
            </div>

            <div className="top-bar" style={{ marginBottom: 14 }}>
              <div className="fl">
                <button
                  type="button"
                  className={statusFilter === 'all' ? 'pill bird' : 'chip'}
                  onClick={() => {
                    setStatusFilter('all');
                    setPage(1);
                  }}
                >
                  Mọi trạng thái
                </button>
                <button
                  type="button"
                  className={statusFilter === 'egg' ? 'pill egg' : 'chip'}
                  onClick={() => {
                    setStatusFilter('egg');
                    setPage(1);
                  }}
                >
                  Trứng · {formatNumber(detail.summary.eggCount)}
                </button>
                <button
                  type="button"
                  className={statusFilter === 'chick' ? 'pill chick' : 'chip'}
                  onClick={() => {
                    setStatusFilter('chick');
                    setPage(1);
                  }}
                >
                  Chim non · {formatNumber(detail.summary.chickCount)}
                </button>
                <button
                  type="button"
                  className={statusFilter === 'bird' ? 'pill bird' : 'chip'}
                  onClick={() => {
                    setStatusFilter('bird');
                    setPage(1);
                  }}
                >
                  Chim bay · {formatNumber(detail.summary.birdCount)}
                </button>
              </div>

              <div className="fl">
                <label htmlFor="word-search" className="lbl" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <Search size={14} />
                  Tìm từ
                </label>
                <input
                  id="word-search"
                  className="inp"
                  placeholder="Từ hoặc nghĩa..."
                  style={{ width: 220 }}
                  value={searchTerm}
                  onChange={(e) => {
                    setSearchTerm(e.target.value);
                    setPage(1);
                  }}
                />
              </div>
            </div>

            {pageWords.length === 0 ? (
              <EmptyState
                title="Không có từ vựng nào"
                description={
                  selectedDeckId !== 'all' || statusFilter !== 'all' || searchTerm
                    ? 'Không có từ nào khớp bộ lọc đang chọn. Hãy thử đổi Tổ, trạng thái hoặc xóa từ khóa tìm kiếm.'
                    : 'Người dùng này chưa có từ vựng nào chưa xóa.'
                }
              />
            ) : (
              <>
                <div className="table-scroll">
                  <table className="tbl">
                    <thead>
                      <tr>
                        <th>Từ</th>
                        <th>Nghĩa</th>
                        <th>Phiên âm</th>
                        <th>Trạng thái</th>
                        <th>Đúng liên tiếp</th>
                        <th>Số lần sai</th>
                        <th>Ôn lại tiếp theo</th>
                      </tr>
                    </thead>
                    <tbody>
                      {pageWords.map((word) => {
                        const due = isWordDueToday(word, todayYmd);
                        const deckName = deckNameMap.get(word.deckId);
                        return (
                          <tr key={word.wordId}>
                            <td>
                              <strong>{word.term}</strong>
                              {selectedDeckId === 'all' && deckName && (
                                <div className="word-extra">Tổ: {deckName}</div>
                              )}
                              {word.example && (
                                <div className="word-extra" title={word.example}>
                                  “{word.example}”
                                </div>
                              )}
                            </td>
                            <td>
                              <div>{word.meaning || '—'}</div>
                              {word.note && <div className="word-extra">Ghi chú: {word.note}</div>}
                            </td>
                            <td className="muted-text">{word.phonetic ?? '—'}</td>
                            <td>
                              <StatusPill status={word.status} />
                            </td>
                            <td>{formatNumber(word.correctStreak)}</td>
                            <td>{formatNumber(word.wrongCount)}</td>
                            <td>
                              <span className={due ? 'due-tag' : undefined}>
                                {formatDateVn(word.nextReviewAt)}
                              </span>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>

                {totalPages > 1 && (
                  <div className="pagination">
                    <div className="lbl">
                      Hiển thị {(safePage - 1) * PAGE_SIZE + 1}–
                      {Math.min(safePage * PAGE_SIZE, filteredWords.length)} /{' '}
                      {formatNumber(filteredWords.length)} từ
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

            <div className="lbl" style={{ marginTop: 14 }}>
              Chỉ hiển thị Tổ và từ có <code className="mono">deleted = false</code>
              {(detail.skippedJunkDecks > 0 || detail.skippedJunkWords > 0) &&
                ` · Đã bỏ qua ${detail.skippedJunkDecks} Tổ rác và ${detail.skippedJunkWords} từ lỗi`}
            </div>
          </div>
        </>
      )}
    </>
  );
}
