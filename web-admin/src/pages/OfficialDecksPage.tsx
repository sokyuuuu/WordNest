import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AlertTriangle, Database, Plus, RefreshCw, Sparkles } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { getFirebaseServices } from '../lib/firebase';
import { deckIconEmoji, formatDateVn, formatNumber } from '../lib/format';
import {
  createAdminContext,
  createOfficialDeck,
  deleteOfficialDeck,
  listOfficialDecks,
  mapOfficialDeckServiceError,
  replaceOfficialDeckWords,
  seedOfficialDecks,
  setOfficialDeckVisible,
  updateOfficialDeckMetadata,
} from '../services/officialDecksService';
import { EmptyState, LoadingSkeletonGrid } from '../components/EmptyState';
import { ErrorBanner } from '../components/ErrorBanner';
import { DeckEditor } from './official-decks/DeckEditor';
import { WordEditor } from './official-decks/WordEditor';
import type {
  OfficialDeck,
  OfficialDeckDiagnostic,
  OfficialDeckMetadataInput,
  OfficialDeckServiceError,
  OfficialDeckWordWrite,
} from '../types/models';

type CategoryFilter = 'all' | 'Cơ bản' | 'IELTS' | 'TOEIC' | 'Chủ đề' | 'hidden';

export function OfficialDecksPage() {
  const { session, isDemoMode, authReady } = useAuth();
  const isDemo = Boolean(isDemoMode || session?.isDemo);

  const [decks, setDecks] = useState<OfficialDeck[]>([]);
  const [diagnostics, setDiagnostics] = useState<OfficialDeckDiagnostic[]>([]);
  const [source, setSource] = useState<'firestore' | 'app-seed-preview'>(
    isDemo ? 'app-seed-preview' : 'firestore',
  );
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [categoryFilter, setCategoryFilter] = useState<CategoryFilter>('all');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [isCreating, setIsCreating] = useState(false);

  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [actionNotice, setActionNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<OfficialDeckServiceError | null>(null);
  const [conflictScope, setConflictScope] = useState<'metadata' | 'words' | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<OfficialDeck | null>(null);

  const [metaResetVersion, setMetaResetVersion] = useState(0);
  const [wordResetVersion, setWordResetVersion] = useState(0);

  const mountedRef = useRef(true);
  const requestSeqRef = useRef(0);
  const mutationInFlightRef = useRef(false);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      requestSeqRef.current += 1;
    };
  }, []);

  const adminCtx = useMemo(() => {
    const db = getFirebaseServices()?.db ?? null;
    return createAdminContext(db, session);
  }, [session]);

  const loadDecks = useCallback(
    async (options?: { selectDeckId?: string | null; resetEditors?: boolean }) => {
      const reqId = ++requestSeqRef.current;
      setLoading(true);
      setLoadError(null);

      try {
        const db = getFirebaseServices()?.db ?? null;
        const result = await listOfficialDecks(db, isDemo);

        if (!mountedRef.current || reqId !== requestSeqRef.current) {
          return;
        }

        if (!result.ok) {
          setLoadError(result.error.message);
          return;
        }

        const nextDecks = result.data.decks;
        setDecks(nextDecks);
        setDiagnostics(result.data.diagnostics);
        setSource(result.data.source);

        setSelectedId((prev) => {
          if (options?.selectDeckId !== undefined) {
            if (options.selectDeckId && nextDecks.some((d) => d.deckId === options.selectDeckId)) {
              return options.selectDeckId;
            }
            return nextDecks[0]?.deckId ?? null;
          }
          if (prev && nextDecks.some((d) => d.deckId === prev)) {
            return prev;
          }
          return nextDecks[0]?.deckId ?? null;
        });

        if (options?.resetEditors) {
          setMetaResetVersion((v) => v + 1);
          setWordResetVersion((v) => v + 1);
          setConflictScope(null);
        }
      } catch (err) {
        if (!mountedRef.current || reqId !== requestSeqRef.current) {
          return;
        }
        const mapped = mapOfficialDeckServiceError(err);
        setLoadError(mapped.message);
      } finally {
        if (mountedRef.current && reqId === requestSeqRef.current) {
          setLoading(false);
        }
      }
    },
    [isDemo],
  );

  useEffect(() => {
    if (!authReady) return;
    if (!session) {
      // Hủy mọi request cũ ngay khi đăng xuất
      requestSeqRef.current += 1;
      setLoading(false);
      return;
    }
    setActionNotice(null);
    setActionError(null);
    setConflictScope(null);
    setIsCreating(false);
    setDeleteTarget(null);
    void loadDecks({ resetEditors: true });
  }, [authReady, session, loadDecks]);

  const hiddenCount = useMemo(() => decks.filter((d) => !d.visible).length, [decks]);

  const filteredDecks = useMemo(() => {
    if (categoryFilter === 'all') return decks;
    if (categoryFilter === 'hidden') return decks.filter((d) => !d.visible);
    return decks.filter((d) => d.category === categoryFilter);
  }, [categoryFilter, decks]);

  const selectedDeck = useMemo(
    () => decks.find((d) => d.deckId === selectedId) ?? filteredDecks[0] ?? null,
    [decks, filteredDecks, selectedId],
  );

  const nextOrder = useMemo(() => {
    if (decks.length === 0) return 1;
    const maxOrder = decks.reduce((acc, d) => Math.max(acc, d.order ?? 0), 0);
    return maxOrder + 1;
  }, [decks]);

  const isBusy = busyAction !== null;

  useEffect(() => {
    if (!deleteTarget) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !isBusy) {
        setDeleteTarget(null);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [deleteTarget, isBusy]);

  async function runExclusiveMutation<T>(
    actionName: string,
    fn: () => Promise<T>,
  ): Promise<T | null> {
    if (mutationInFlightRef.current) {
      return null;
    }
    mutationInFlightRef.current = true;
    setBusyAction(actionName);
    setActionError(null);
    setActionNotice(null);

    try {
      return await fn();
    } catch (err) {
      if (mountedRef.current) {
        setActionError(mapOfficialDeckServiceError(err));
      }
      return null;
    } finally {
      mutationInFlightRef.current = false;
      if (mountedRef.current) {
        setBusyAction(null);
      }
    }
  }

  async function handleSeedDecks() {
    if (isDemo) return;
    await runExclusiveMutation('seed', async () => {
      const res = await seedOfficialDecks(adminCtx);
      if (!mountedRef.current) return;
      if (!res.ok) {
        setActionError(res.error);
        return;
      }
      const { created, skipped } = res.data;
      setActionNotice(
        `Đã khởi tạo 5 Tổ mẫu xong: tạo mới ${formatNumber(created)} Tổ, bỏ qua ${formatNumber(skipped)} Tổ đã tồn tại.`,
      );
      await loadDecks({ resetEditors: true });
    });
  }

  async function handleSubmitDeck(input: OfficialDeckMetadataInput): Promise<boolean> {
    if (isDemo) return false;

    const outcome = await runExclusiveMutation(isCreating ? 'create' : 'update', async () => {
      if (isCreating) {
        const res = await createOfficialDeck(adminCtx, {
          ...input,
          words: [],
        });
        if (!mountedRef.current) return false;
        if (!res.ok) {
          setActionError(res.error);
          return false;
        }
        setIsCreating(false);
        setConflictScope(null);
        setActionNotice(`Đã tạo Tổ mới “${input.name}” (${input.visible ? 'đang hiện' : 'đang ẩn nháp'}).`);
        await loadDecks({ selectDeckId: res.data.deckId, resetEditors: true });
        return true;
      }

      if (!selectedDeck) return false;
      const res = await updateOfficialDeckMetadata(
        adminCtx,
        selectedDeck.deckId,
        input,
        selectedDeck.updatedAtRevision,
      );
      if (!mountedRef.current) return false;
      if (!res.ok) {
        setActionError(res.error);
        if (res.error.code === 'conflict') {
          setConflictScope('metadata');
        }
        return false;
      }
      setConflictScope(null);
      setActionNotice(`Đã cập nhật thông tin Tổ “${input.name}”.`);
      await loadDecks({ selectDeckId: selectedDeck.deckId, resetEditors: true });
      return true;
    });

    return outcome === true;
  }

  async function handleToggleVisible(deck: OfficialDeck, nextVisible: boolean) {
    if (isDemo) return;
    await runExclusiveMutation(`visible-${deck.deckId}`, async () => {
      const res = await setOfficialDeckVisible(
        adminCtx,
        deck.deckId,
        nextVisible,
        deck.updatedAtRevision,
      );
      if (!mountedRef.current) return;
      if (!res.ok) {
        setActionError(res.error);
        if (res.error.code === 'conflict') {
          setSelectedId(deck.deckId);
          setConflictScope('metadata');
        }
        return;
      }
      setConflictScope(null);
      setActionNotice(
        `Đã ${nextVisible ? 'bật hiển thị' : 'ẩn'} Tổ “${deck.name}” trên ứng dụng.`,
      );
      await loadDecks({ selectDeckId: deck.deckId, resetEditors: true });
    });
  }

  async function handleConfirmDelete() {
    if (isDemo || !deleteTarget) return;
    const target = deleteTarget;
    await runExclusiveMutation('delete', async () => {
      const res = await deleteOfficialDeck(adminCtx, target.deckId, target.updatedAtRevision);
      if (!mountedRef.current) return;
      if (!res.ok) {
        setActionError(res.error);
        setDeleteTarget(null);
        if (res.error.code === 'conflict') {
          setConflictScope('metadata');
        }
        return;
      }
      setDeleteTarget(null);
      setConflictScope(null);
      setActionNotice(`Đã xóa Tổ “${target.name}” khỏi Kho Tổ chính thức.`);
      await loadDecks({ resetEditors: true });
    });
  }

  async function handleSaveWords(nextWords: OfficialDeckWordWrite[]): Promise<boolean> {
    if (isDemo || !selectedDeck) return false;

    const outcome = await runExclusiveMutation('words', async () => {
      const res = await replaceOfficialDeckWords(
        adminCtx,
        selectedDeck.deckId,
        nextWords,
        selectedDeck.updatedAtRevision,
      );
      if (!mountedRef.current) return false;
      if (!res.ok) {
        setActionError(res.error);
        if (res.error.code === 'conflict') {
          setConflictScope('words');
        }
        return false;
      }
      setConflictScope(null);
      setActionNotice(
        `Đã lưu danh sách ${formatNumber(res.data.wordCount)} từ cho Tổ “${selectedDeck.name}”.`,
      );
      await loadDecks({ selectDeckId: selectedDeck.deckId, resetEditors: true });
      return true;
    });

    return outcome === true;
  }

  function handleReloadAfterConflict() {
    setActionError(null);
    setConflictScope(null);
    void loadDecks({ selectDeckId: selectedDeck?.deckId, resetEditors: true });
  }

  return (
    <>
      <div className="top-bar">
        <div>
          <h1 className="page-title">Kho Tổ chính thức</h1>
          <div className="lbl" style={{ marginTop: 4 }}>
            Thay đổi có hiệu lực ngay trên app, không cần build lại APK.
          </div>
        </div>
        <div className="fl">
          <span className="chip">
            <Database size={13} />
            {source === 'app-seed-preview'
              ? 'Xem trước mẫu (chưa lưu Firestore)'
              : `Firestore: officialDecks · ${formatNumber(decks.length)} Tổ`}
          </span>
          <button
            type="button"
            className="btn btn-ghost"
            onClick={() => void loadDecks({ resetEditors: true })}
            disabled={loading || isBusy}
          >
            <RefreshCw size={14} />
            Tải lại
          </button>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => void handleSeedDecks()}
            disabled={isDemo || loading || isBusy}
            title={
              isDemo
                ? 'Chế độ Xem thử chỉ cho phép xem, không thể ghi dữ liệu lên Firestore.'
                : 'Tạo các Tổ mẫu còn thiếu trên Firestore, giữ nguyên các Tổ đã có.'
            }
          >
            <Sparkles size={15} />
            {busyAction === 'seed' ? 'Đang khởi tạo...' : 'Khởi tạo 5 Tổ mẫu'}
          </button>
          <button
            type="button"
            className="btn"
            onClick={() => {
              setIsCreating(true);
              setActionError(null);
              setConflictScope(null);
            }}
            disabled={isDemo || isBusy}
            title={
              isDemo
                ? 'Chế độ Xem thử chỉ cho phép xem, không thể tạo Tổ mới.'
                : 'Tạo một Tổ chính thức mới ở trạng thái ẩn (nháp).'
            }
          >
            <Plus size={16} />
            Thêm Tổ
          </button>
        </div>
      </div>

      {isDemo && (
        <div className="banner warn" role="status">
          <span>
            <strong>Chế độ Xem thử (chỉ đọc):</strong> Bạn đang xem bản xem trước 5 Tổ mẫu cục bộ,
            chưa ghi lên Firestore. Đăng nhập tài khoản quản trị thật để khởi tạo, thêm, sửa, xóa
            hoặc nhập CSV lên máy chủ.
          </span>
        </div>
      )}

      {actionNotice && (
        <div className="banner info" role="status">
          <span>{actionNotice}</span>
        </div>
      )}

      {loadError && (
        <ErrorBanner
          message={loadError}
          onRetry={() => void loadDecks({ resetEditors: true })}
          retryDisabled={loading || isBusy}
        />
      )}

      {actionError && (
        <ErrorBanner
          message={actionError.message}
          onRetry={
            actionError.code === 'conflict'
              ? handleReloadAfterConflict
              : actionError.retryable
                ? () => setActionError(null)
                : undefined
          }
          retryLabel={actionError.code === 'conflict' ? 'Tải lại dữ liệu mới nhất' : 'Đóng thông báo'}
          retryDisabled={loading || isBusy}
        />
      )}

      {diagnostics.length > 0 && (
        <div className="banner warn" role="status" style={{ flexDirection: 'column', gap: 6 }}>
          <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap' }}>
            <AlertTriangle size={16} style={{ flex: 'none', marginTop: 2 }} />
            <span>
              Phát hiện <strong>{formatNumber(diagnostics.length)}</strong> Tổ trên Firestore đang có
              cấu trúc cũ hoặc thiếu trường bắt buộc. Các Tổ thiếu cờ hiển thị đã được tạm ẩn an toàn —
              hãy chọn từng Tổ bên dưới để kiểm tra và chuẩn hóa.
            </span>
          </div>
        </div>
      )}

      {loading ? (
        <LoadingSkeletonGrid cards={2} />
      ) : (
        <div className="split-grid-2-1">
          <div className="card">
            <div className="fl" style={{ marginBottom: 12 }}>
              <button
                type="button"
                className={categoryFilter === 'all' ? 'pill bird' : 'chip'}
                onClick={() => setCategoryFilter('all')}
              >
                Tất cả · {formatNumber(decks.length)}
              </button>
              {(['Cơ bản', 'IELTS', 'TOEIC', 'Chủ đề'] as const).map((cat) => (
                <button
                  key={cat}
                  type="button"
                  className={categoryFilter === cat ? 'pill bird' : 'chip'}
                  onClick={() => setCategoryFilter(cat)}
                >
                  {cat}
                </button>
              ))}
              <button
                type="button"
                className={categoryFilter === 'hidden' ? 'pill egg' : 'chip'}
                onClick={() => setCategoryFilter('hidden')}
              >
                Đang ẩn · {formatNumber(hiddenCount)}
              </button>
            </div>

            {decks.length === 0 && !loadError ? (
              <EmptyState
                title="Kho Tổ chính thức trên Firestore đang trống"
                description="Bạn có thể khởi tạo nhanh 5 Tổ mẫu chuẩn của WordNest hoặc tự tạo Tổ chính thức mới."
                action={
                  <div className="fl">
                    <button
                      type="button"
                      className="btn"
                      onClick={() => void handleSeedDecks()}
                      disabled={isDemo || isBusy}
                    >
                      <Sparkles size={15} />
                      Khởi tạo 5 Tổ mẫu
                    </button>
                    <button
                      type="button"
                      className="btn btn-secondary"
                      onClick={() => setIsCreating(true)}
                      disabled={isDemo || isBusy}
                    >
                      <Plus size={15} />
                      Thêm Tổ mới
                    </button>
                  </div>
                }
              />
            ) : filteredDecks.length === 0 ? (
              <EmptyState
                title="Chưa có Tổ thuộc nhóm này"
                description="Chọn bộ lọc “Tất cả” để xem đầy đủ danh sách."
              />
            ) : (
              <div className="table-scroll">
                <table className="tbl">
                  <thead>
                    <tr>
                      <th>Tổ</th>
                      <th>Loại</th>
                      <th>Số từ</th>
                      <th>Phiên bản</th>
                      <th>Hiển thị</th>
                      <th>Cập nhật</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {filteredDecks.map((deck) => {
                      const isSelected = !isCreating && selectedDeck?.deckId === deck.deckId;
                      const toggleDisabled = isDemo || isBusy || deck.canRepair === false;
                      return (
                        <tr
                          key={deck.deckId}
                          className={`clickable-row ${isSelected ? 'selected-row' : ''}`}
                          onClick={() => {
                            setIsCreating(false);
                            setSelectedId(deck.deckId);
                            setActionError(null);
                            setConflictScope(null);
                          }}
                        >
                          <td>
                            <div className="fl" style={{ gap: 8, flexWrap: 'nowrap' }}>
                              <span>{deckIconEmoji(deck.icon)}</span>
                              <strong>{deck.name}</strong>
                              {deck.isLegacySchema && (
                                <span
                                  className="pill egg"
                                  title="Tổ đang dùng cấu trúc cũ, cần kiểm tra và chuẩn hóa"
                                >
                                  Cần chuẩn hóa
                                </span>
                              )}
                            </div>
                          </td>
                          <td>{deck.category}</td>
                          <td>{formatNumber(deck.wordCount)}</td>
                          <td className="mono">{deck.version}</td>
                          <td>
                            <label
                              className="fl"
                              style={{
                                gap: 6,
                                flexWrap: 'nowrap',
                                cursor: toggleDisabled ? 'not-allowed' : 'pointer',
                                color: toggleDisabled ? 'var(--wn-text-muted)' : 'var(--wn-text)',
                              }}
                              onClick={(e) => e.stopPropagation()}
                              title={
                                isDemo
                                  ? 'Chế độ Xem thử không thể bật/ẩn Tổ'
                                  : deck.visible
                                    ? 'Nhấn để ẩn Tổ khỏi ứng dụng'
                                    : 'Nhấn để hiển thị Tổ trên ứng dụng'
                              }
                            >
                              <input
                                type="checkbox"
                                aria-label={`Hiển thị Tổ ${deck.name}`}
                                checked={deck.visible}
                                disabled={toggleDisabled}
                                onChange={(e) => void handleToggleVisible(deck, e.target.checked)}
                              />
                              <span>{deck.visible ? 'Hiện' : 'Ẩn'}</span>
                            </label>
                          </td>
                          <td>{formatDateVn(deck.updatedAt)}</td>
                          <td>
                            <span style={{ color: 'var(--wn-primary)', fontWeight: 500 }}>
                              {isSelected ? 'Đang chọn' : 'Xem'}
                            </span>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}

            {!isCreating && selectedDeck && (
              <WordEditor
                deck={selectedDeck}
                resetVersion={wordResetVersion}
                isDemo={isDemo}
                saving={isBusy}
                hasConflict={conflictScope === 'words'}
                onSaveWords={handleSaveWords}
                onReloadFromServer={handleReloadAfterConflict}
              />
            )}
          </div>

          <DeckEditor
            mode={isCreating ? 'create' : 'edit'}
            deck={isCreating ? null : selectedDeck}
            existingDecks={decks}
            nextOrder={nextOrder}
            resetVersion={metaResetVersion}
            isDemo={isDemo}
            saving={isBusy}
            serverError={actionError}
            hasConflict={conflictScope === 'metadata'}
            onSubmit={handleSubmitDeck}
            onCancelCreate={() => {
              setIsCreating(false);
              setActionError(null);
            }}
            onReloadFromServer={handleReloadAfterConflict}
            onRequestDelete={(deckToDelete) => setDeleteTarget(deckToDelete)}
          />
        </div>
      )}

      {deleteTarget && (
        <div
          className="modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-labelledby="delete-deck-modal-title"
          onClick={() => {
            if (!isBusy) setDeleteTarget(null);
          }}
        >
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <h2 id="delete-deck-modal-title" style={{ margin: 0, fontSize: 18 }}>
              Xác nhận xóa Tổ chính thức
            </h2>
            <p style={{ margin: 0, lineHeight: 1.55, color: 'var(--wn-text-nav)' }}>
              Xóa Tổ “<strong>{deleteTarget.name}</strong>”? Toàn bộ{' '}
              <strong>{formatNumber(deleteTarget.wordCount)}</strong> từ bên trong cũng sẽ bị xóa.
              Hành động này không thể hoàn tác.
            </p>
            <div className="fl" style={{ justifyContent: 'flex-end', marginTop: 6 }}>
              <button
                type="button"
                className="btn btn-ghost"
                onClick={() => setDeleteTarget(null)}
                disabled={isBusy}
              >
                Hủy
              </button>
              <button
                type="button"
                className="btn btn-danger"
                onClick={() => void handleConfirmDelete()}
                disabled={isBusy || isDemo}
              >
                {busyAction === 'delete' ? 'Đang xóa...' : 'Xác nhận xóa'}
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
