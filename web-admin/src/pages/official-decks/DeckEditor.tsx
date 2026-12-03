import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { AlertTriangle, Lock, Plus, RefreshCw, Save, Trash2 } from 'lucide-react';
import {
  DECK_COLOR_TOKENS,
  deckIconEmoji,
  deckIconLabel,
  normalizeDeckIconKey,
} from '../../lib/format';
import {
  OFFICIAL_DECK_CATEGORIES,
  OFFICIAL_DECK_COLORS,
  OFFICIAL_DECK_ICONS,
  OFFICIAL_DECK_LIMITS,
  isOfficialDeckColor,
  unicodeLength,
  validateOfficialDeckMetadata,
} from '../../lib/officialDeckValidation';
import type {
  OfficialDeck,
  OfficialDeckCategory,
  OfficialDeckColor,
  OfficialDeckIcon,
  OfficialDeckMetadataInput,
  OfficialDeckServiceError,
} from '../../types/models';

export interface DeckEditorProps {
  mode: 'create' | 'edit';
  deck: OfficialDeck | null;
  existingDecks: OfficialDeck[];
  nextOrder: number;
  resetVersion: number;
  isDemo: boolean;
  saving: boolean;
  serverError: OfficialDeckServiceError | null;
  hasConflict: boolean;
  onSubmit: (input: OfficialDeckMetadataInput) => Promise<boolean>;
  onCancelCreate?: () => void;
  onReloadFromServer?: () => void;
  onRequestDelete?: (deck: OfficialDeck) => void;
}

interface DraftState {
  name: string;
  description: string;
  category: OfficialDeckCategory;
  icon: OfficialDeckIcon;
  color: OfficialDeckColor;
  version: string;
  orderText: string;
  visible: boolean;
}

function buildInitialDraft(
  mode: 'create' | 'edit',
  deck: OfficialDeck | null,
  nextOrder: number,
): DraftState {
  if (mode === 'create' || !deck) {
    return {
      name: '',
      description: '',
      category: 'Chủ đề',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      orderText: String(Math.max(0, Math.min(OFFICIAL_DECK_LIMITS.maxOrder, nextOrder))),
      visible: false,
    };
  }

  const normalizedIcon = normalizeDeckIconKey(deck.icon) ?? 'book';
  const normalizedColor: OfficialDeckColor = isOfficialDeckColor(deck.color) ? deck.color : 'mint';

  return {
    name: deck.name,
    description: deck.description,
    category: deck.category,
    icon: normalizedIcon,
    color: normalizedColor,
    version: deck.version || 'v1',
    orderText: String(deck.order ?? 0),
    visible: deck.visible,
  };
}

export function DeckEditor({
  mode,
  deck,
  existingDecks,
  nextOrder,
  resetVersion,
  isDemo,
  saving,
  serverError,
  hasConflict,
  onSubmit,
  onCancelCreate,
  onReloadFromServer,
  onRequestDelete,
}: DeckEditorProps) {
  const [draft, setDraft] = useState<DraftState>(() => buildInitialDraft(mode, deck, nextOrder));
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [confirmDiscardReload, setConfirmDiscardReload] = useState(false);

  const deckKey = mode === 'create' ? '__create__' : (deck?.deckId ?? '__none__');

  useEffect(() => {
    setDraft(buildInitialDraft(mode, deck, nextOrder));
    setFieldErrors({});
    setConfirmDiscardReload(false);
    // Chỉ nạp lại form khi chuyển mode, đổi Tổ đang chọn hoặc cha tăng resetVersion (sau commit/tải lại có chủ đích).
    // Không reset khi có lỗi/xung đột để giữ trọn bản nháp người dùng.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mode, deckKey, resetVersion]);

  const mergedFieldErrors = useMemo(
    () => ({
      ...(serverError?.fieldErrors ?? {}),
      ...fieldErrors,
    }),
    [fieldErrors, serverError?.fieldErrors],
  );

  const duplicateNameMatch = useMemo(() => {
    const trimmed = draft.name.trim().toLowerCase();
    if (!trimmed) return null;
    return (
      existingDecks.find(
        (d) =>
          d.deckId !== (mode === 'edit' ? deck?.deckId : undefined) &&
          d.name.trim().toLowerCase() === trimmed,
      ) ?? null
    );
  }, [deck?.deckId, draft.name, existingDecks, mode]);

  const unrepairableLegacy = mode === 'edit' && deck?.isLegacySchema && deck.canRepair === false;
  const inputsDisabled = isDemo || saving || Boolean(unrepairableLegacy);

  if (mode === 'edit' && !deck) {
    return (
      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        <div className="top-bar">
          <strong>Thông tin Tổ</strong>
        </div>
        <div className="lbl">Chọn một Tổ bên trái để xem hoặc chỉnh sửa, hoặc bấm “Thêm Tổ” để tạo mới.</div>
      </div>
    );
  }

  async function handleSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (inputsDisabled) return;

    const parsedOrder =
      draft.orderText.trim() !== '' && /^-?\d+$/.test(draft.orderText.trim())
        ? Number.parseInt(draft.orderText.trim(), 10)
        : Number.NaN;

    const validation = validateOfficialDeckMetadata(
      {
        name: draft.name,
        description: draft.description,
        category: draft.category,
        icon: draft.icon,
        color: draft.color,
        version: draft.version,
        order: parsedOrder,
        visible: draft.visible,
      },
      { requireVisible: true },
    );

    if (!validation.ok || !validation.value) {
      setFieldErrors(validation.fieldErrors);
      return;
    }

    setFieldErrors({});
    await onSubmit({
      name: validation.value.name,
      description: validation.value.description,
      category: validation.value.category,
      icon: validation.value.icon,
      color: validation.value.color,
      version: validation.value.version,
      order: validation.value.order,
      visible: validation.value.visible,
    });
  }

  return (
    <form
      className="card"
      style={{ display: 'flex', flexDirection: 'column', gap: 14 }}
      onSubmit={handleSubmit}
      noValidate
    >
      <div className="top-bar">
        <strong>{mode === 'create' ? 'Tạo Tổ chính thức mới' : 'Thông tin Tổ'}</strong>
        {isDemo ? (
          <span className="chip">
            <Lock size={12} />
            Chỉ xem (Xem thử)
          </span>
        ) : mode === 'create' ? (
          <span className="pill egg">Bản nháp mới</span>
        ) : (
          <span className="mono muted-text" title="Mã Tổ bất biến">
            {deck?.deckId}
          </span>
        )}
      </div>

      {hasConflict && (
        <div className="banner warn" role="alert" style={{ flexDirection: 'column', gap: 8 }}>
          <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap' }}>
            <AlertTriangle size={16} style={{ flex: 'none', marginTop: 2 }} />
            <span>
              Tổ đã được cập nhật từ phiên quản trị khác. Bản nháp của bạn vẫn đang được giữ nguyên — hãy tải lại bản mới nhất trước khi lưu đè.
            </span>
          </div>
          {onReloadFromServer && (
            <div className="fl">
              {!confirmDiscardReload ? (
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => setConfirmDiscardReload(true)}
                  disabled={saving}
                >
                  <RefreshCw size={14} />
                  Tải lại dữ liệu mới nhất
                </button>
              ) : (
                <>
                  <button
                    type="button"
                    className="btn btn-danger"
                    onClick={() => {
                      setConfirmDiscardReload(false);
                      onReloadFromServer();
                    }}
                    disabled={saving}
                  >
                    Xác nhận bỏ nháp và tải lại
                  </button>
                  <button
                    type="button"
                    className="btn btn-ghost"
                    onClick={() => setConfirmDiscardReload(false)}
                    disabled={saving}
                  >
                    Giữ bản nháp
                  </button>
                </>
              )}
            </div>
          )}
        </div>
      )}

      {mode === 'edit' && deck?.isLegacySchema && (
        <div
          className={`banner ${deck.canRepair === false ? 'error' : 'warn'}`}
          role="status"
          style={{ flexDirection: 'column', gap: 6 }}
        >
          <strong>
            {deck.canRepair === false
              ? 'Tổ lỗi cấu trúc bất biến (không thể tự sửa trên giao diện)'
              : 'Tổ đang dùng cấu trúc cũ hoặc thiếu trường chuẩn'}
          </strong>
          <ul style={{ margin: 0, paddingLeft: 18 }}>
            {(deck.diagnosticReasons ?? []).map((reason, idx) => (
              <li key={idx}>{reason}</li>
            ))}
          </ul>
          {deck.canRepair !== false && (
            <span>
              Kiểm tra các trường dưới đây rồi bấm <strong>Lưu thông tin Tổ</strong> để chuẩn hóa theo cấu trúc mới (trạng thái đang mặc định ẩn an toàn).
            </span>
          )}
        </div>
      )}

      <div className="field">
        <div className="top-bar">
          <label htmlFor="deck-name" className="lbl">
            Tên Tổ *
          </label>
          <span className="lbl" style={{ fontSize: 11 }}>
            {unicodeLength(draft.name.trim())}/{OFFICIAL_DECK_LIMITS.maxNameLength}
          </span>
        </div>
        <input
          id="deck-name"
          name="name"
          className="inp"
          value={draft.name}
          onChange={(e) => {
            setDraft((prev) => ({ ...prev, name: e.target.value }));
            if (fieldErrors.name) setFieldErrors((prev) => ({ ...prev, name: '' }));
          }}
          placeholder="Ví dụ: IELTS Học thuật cơ bản"
          disabled={inputsDisabled}
          aria-invalid={Boolean(mergedFieldErrors.name)}
        />
        {mergedFieldErrors.name && <span className="field-error">{mergedFieldErrors.name}</span>}
        {!mergedFieldErrors.name && duplicateNameMatch && (
          <span className="lbl" style={{ color: 'var(--wn-warn-text)' }}>
            Cảnh báo: Tên này trùng với Tổ “{duplicateNameMatch.name}” đã có. Bạn vẫn có thể lưu vì mỗi Tổ có mã riêng.
          </span>
        )}
      </div>

      <div className="field">
        <div className="top-bar">
          <label htmlFor="deck-desc" className="lbl">
            Mô tả
          </label>
          <span className="lbl" style={{ fontSize: 11 }}>
            {unicodeLength(draft.description.trim())}/{OFFICIAL_DECK_LIMITS.maxDescriptionLength}
          </span>
        </div>
        <textarea
          id="deck-desc"
          name="description"
          className="textarea"
          value={draft.description}
          onChange={(e) => {
            setDraft((prev) => ({ ...prev, description: e.target.value }));
            if (fieldErrors.description) setFieldErrors((prev) => ({ ...prev, description: '' }));
          }}
          placeholder="Mô tả ngắn nội dung và mục tiêu của Tổ"
          disabled={inputsDisabled}
          aria-invalid={Boolean(mergedFieldErrors.description)}
        />
        {mergedFieldErrors.description && (
          <span className="field-error">{mergedFieldErrors.description}</span>
        )}
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
        <div className="field">
          <label htmlFor="deck-category" className="lbl">
            Danh mục *
          </label>
          <select
            id="deck-category"
            name="category"
            className="sel"
            value={draft.category}
            onChange={(e) =>
              setDraft((prev) => ({ ...prev, category: e.target.value as OfficialDeckCategory }))
            }
            disabled={inputsDisabled}
          >
            {OFFICIAL_DECK_CATEGORIES.map((cat) => (
              <option key={cat} value={cat}>
                {cat}
              </option>
            ))}
          </select>
          {mergedFieldErrors.category && (
            <span className="field-error">{mergedFieldErrors.category}</span>
          )}
        </div>

        <div className="field">
          <label htmlFor="deck-version" className="lbl">
            Phiên bản *
          </label>
          <input
            id="deck-version"
            name="version"
            className="inp mono"
            value={draft.version}
            onChange={(e) => {
              setDraft((prev) => ({ ...prev, version: e.target.value }));
              if (fieldErrors.version) setFieldErrors((prev) => ({ ...prev, version: '' }));
            }}
            placeholder="v1"
            disabled={inputsDisabled}
            aria-invalid={Boolean(mergedFieldErrors.version)}
          />
          {mergedFieldErrors.version && (
            <span className="field-error">{mergedFieldErrors.version}</span>
          )}
        </div>
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10, alignItems: 'end' }}>
        <div className="field">
          <label htmlFor="deck-order" className="lbl">
            Thứ tự hiển thị *
          </label>
          <input
            id="deck-order"
            name="order"
            type="number"
            min={OFFICIAL_DECK_LIMITS.minOrder}
            max={OFFICIAL_DECK_LIMITS.maxOrder}
            step={1}
            className="inp"
            value={draft.orderText}
            onChange={(e) => {
              setDraft((prev) => ({ ...prev, orderText: e.target.value }));
              if (fieldErrors.order) setFieldErrors((prev) => ({ ...prev, order: '' }));
            }}
            disabled={inputsDisabled}
            aria-invalid={Boolean(mergedFieldErrors.order)}
          />
          {mergedFieldErrors.order && <span className="field-error">{mergedFieldErrors.order}</span>}
        </div>

        <div className="field">
          <label
            htmlFor="deck-visible"
            className="fl"
            style={{
              height: 40,
              padding: '0 10px',
              borderRadius: 'var(--wn-radius-sm)',
              border: '1px solid var(--wn-border)',
              cursor: inputsDisabled ? 'not-allowed' : 'pointer',
            }}
          >
            <input
              id="deck-visible"
              type="checkbox"
              checked={draft.visible}
              onChange={(e) => setDraft((prev) => ({ ...prev, visible: e.target.checked }))}
              disabled={inputsDisabled}
            />
            <span style={{ fontSize: 13, fontWeight: 600 }}>
              {draft.visible ? 'Hiển thị trên app' : 'Đang ẩn (nháp)'}
            </span>
          </label>
        </div>
      </div>

      {mode === 'create' && (
        <div className="lbl">
          Mặc định Tổ mới ở trạng thái ẩn (nháp) để bạn bổ sung từ vựng trước khi phát hành cho học viên.
        </div>
      )}

      <div className="field">
        <span className="lbl">Biểu tượng *</span>
        <div className="fl" role="group" aria-label="Chọn biểu tượng Tổ">
          {OFFICIAL_DECK_ICONS.map((iconKey) => {
            const active = draft.icon === iconKey;
            return (
              <button
                key={iconKey}
                type="button"
                className={active ? 'pill bird' : 'chip'}
                aria-pressed={active}
                onClick={() => setDraft((prev) => ({ ...prev, icon: iconKey }))}
                disabled={inputsDisabled}
                title={deckIconLabel(iconKey)}
              >
                <span>{deckIconEmoji(iconKey)}</span>
                <span>{deckIconLabel(iconKey)}</span>
              </button>
            );
          })}
        </div>
        {mergedFieldErrors.icon && <span className="field-error">{mergedFieldErrors.icon}</span>}
      </div>

      <div className="field">
        <span className="lbl">Màu sắc *</span>
        <div className="fl" role="group" aria-label="Chọn màu sắc Tổ">
          {OFFICIAL_DECK_COLORS.map((colorKey) => {
            const active = draft.color === colorKey;
            const token = DECK_COLOR_TOKENS[colorKey];
            return (
              <button
                key={colorKey}
                type="button"
                className={active ? 'pill bird' : 'chip'}
                aria-pressed={active}
                onClick={() => setDraft((prev) => ({ ...prev, color: colorKey }))}
                disabled={inputsDisabled}
              >
                <span
                  className="deck-swatch"
                  style={{
                    background: token?.bg ?? '#E3F5ED',
                    borderColor: token?.border ?? '#A8E0C9',
                  }}
                />
                <span>{token?.label ?? colorKey}</span>
              </button>
            );
          })}
        </div>
        {mergedFieldErrors.color && <span className="field-error">{mergedFieldErrors.color}</span>}
      </div>

      {isDemo && (
        <div className="lbl">
          Chế độ Xem thử chỉ cho phép xem. Đăng nhập tài khoản admin thật để tạo hoặc cập nhật Tổ.
        </div>
      )}

      <div className="fl" style={{ justifyContent: 'space-between', marginTop: 4 }}>
        <div className="fl">
          <button type="submit" className="btn" disabled={inputsDisabled}>
            {mode === 'create' ? <Plus size={16} /> : <Save size={16} />}
            {saving
              ? 'Đang lưu...'
              : mode === 'create'
                ? 'Tạo Tổ mới'
                : 'Lưu thông tin Tổ'}
          </button>
          {mode === 'create' && onCancelCreate && (
            <button
              type="button"
              className="btn btn-ghost"
              onClick={onCancelCreate}
              disabled={saving}
            >
              Hủy
            </button>
          )}
        </div>

        {mode === 'edit' && deck && onRequestDelete && (
          <button
            type="button"
            className="btn btn-danger"
            onClick={() => onRequestDelete(deck)}
            disabled={isDemo || saving}
          >
            <Trash2 size={15} />
            Xóa Tổ
          </button>
        )}
      </div>
    </form>
  );
}
