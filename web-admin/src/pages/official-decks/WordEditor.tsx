import { useEffect, useMemo, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
import {
  AlertTriangle,
  Check,
  FileUp,
  Pencil,
  Plus,
  RefreshCw,
  RotateCcw,
  Save,
  Trash2,
  X,
} from 'lucide-react';
import { StatusPill } from '../../components/StatusPill';
import {
  FIRESTORE_PREFLIGHT_MAX_BYTES,
  estimateOfficialDeckDocumentBytes,
} from '../../lib/firestoreSize';
import {
  MAX_CSV_FILE_BYTES,
  formatNumber,
  parseWordsCsv,
  type CsvParseResult,
} from '../../lib/format';
import {
  OFFICIAL_DECK_LIMITS,
  OFFICIAL_WORD_STATUSES,
  normalizeTermKey,
  validateOfficialDeckWord,
  validateOfficialDeckWords,
} from '../../lib/officialDeckValidation';
import type {
  OfficialDeck,
  OfficialDeckWord,
  OfficialDeckWordWrite,
  WordStatusKey,
} from '../../types/models';

export interface WordEditorProps {
  deck: OfficialDeck;
  resetVersion: number;
  isDemo: boolean;
  saving: boolean;
  hasConflict: boolean;
  onSaveWords: (nextWords: OfficialDeckWordWrite[]) => Promise<boolean>;
  onReloadFromServer?: () => void;
}

interface WordFormDraft {
  term: string;
  meaning: string;
  phonetic: string;
  example: string;
  note: string;
  status: WordStatusKey;
}

type CsvImportMode = 'append' | 'replace';

const EMPTY_WORD_FORM: WordFormDraft = {
  term: '',
  meaning: '',
  phonetic: '',
  example: '',
  note: '',
  status: 'egg',
};

function toWriteWords(words: OfficialDeckWord[]): OfficialDeckWordWrite[] {
  return words.map((w) => ({
    term: w.term,
    meaning: w.meaning,
    phonetic: w.phonetic ?? null,
    example: w.example ?? null,
    note: w.note ?? null,
    status: w.status ?? 'egg',
  }));
}

function toWordForm(word: OfficialDeckWordWrite): WordFormDraft {
  return {
    term: word.term,
    meaning: word.meaning,
    phonetic: word.phonetic ?? '',
    example: word.example ?? '',
    note: word.note ?? '',
    status: word.status,
  };
}

function sameWordsList(a: OfficialDeckWordWrite[], b: OfficialDeckWordWrite[]): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (
      a[i].term !== b[i].term ||
      a[i].meaning !== b[i].meaning ||
      a[i].phonetic !== b[i].phonetic ||
      a[i].example !== b[i].example ||
      a[i].note !== b[i].note ||
      a[i].status !== b[i].status
    ) {
      return false;
    }
  }
  return true;
}

export function WordEditor({
  deck,
  resetVersion,
  isDemo,
  saving,
  hasConflict,
  onSaveWords,
  onReloadFromServer,
}: WordEditorProps) {
  const baseWords = useMemo(() => toWriteWords(deck.words), [deck.words]);
  const [draftWords, setDraftWords] = useState<OfficialDeckWordWrite[]>(baseWords);
  const [searchTerm, setSearchTerm] = useState('');
  const [addForm, setAddForm] = useState<WordFormDraft>(EMPTY_WORD_FORM);
  const [addError, setAddError] = useState<string | null>(null);
  const [editingIndex, setEditingIndex] = useState<number | null>(null);
  const [editForm, setEditForm] = useState<WordFormDraft>(EMPTY_WORD_FORM);
  const [editError, setEditError] = useState<string | null>(null);
  const [saveValidationError, setSaveValidationError] = useState<string | null>(null);
  const [csvImport, setCsvImport] = useState<{
    fileName: string;
    parsed: CsvParseResult;
    mode: CsvImportMode;
  } | null>(null);
  const [confirmDiscardReload, setConfirmDiscardReload] = useState(false);

  const fileInputRef = useRef<HTMLInputElement | null>(null);

  useEffect(() => {
    setDraftWords(toWriteWords(deck.words));
    setSearchTerm('');
    setAddForm(EMPTY_WORD_FORM);
    setAddError(null);
    setEditingIndex(null);
    setEditError(null);
    setSaveValidationError(null);
    setCsvImport(null);
    setConfirmDiscardReload(false);
    // Chỉ đồng bộ lại khi đổi Tổ hoặc cha tăng resetVersion (sau khi lưu thành công hoặc xác nhận tải lại).
    // Không tự xóa bản nháp khi gặp lỗi mạng/quota/xung đột.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [deck.deckId, resetVersion]);

  const isDirty = useMemo(() => !sameWordsList(draftWords, baseWords), [baseWords, draftWords]);

  const estimatedBytes = useMemo(
    () =>
      estimateOfficialDeckDocumentBytes(deck.deckId, {
        name: deck.name,
        description: deck.description,
        category: deck.category,
        icon: deck.icon,
        color: deck.color,
        version: deck.version,
        visible: deck.visible,
        order: deck.order ?? 0,
        wordCount: draftWords.length,
        words: draftWords,
        createdAt: { seconds: 1700000000, nanoseconds: 0 },
        updatedAt: { seconds: 1700000000, nanoseconds: 0 },
        createdBy: deck.createdBy ?? 'admin-uid-placeholder',
        updatedBy: deck.updatedBy ?? 'admin-uid-placeholder',
      }),
    [deck, draftWords],
  );

  const estimatedKiB = Math.ceil(estimatedBytes / 1024);
  const limitKiB = Math.floor(FIRESTORE_PREFLIGHT_MAX_BYTES / 1024);
  const isOverPreflightSize = estimatedBytes > FIRESTORE_PREFLIGHT_MAX_BYTES;
  const isOverWordCount = draftWords.length > OFFICIAL_DECK_LIMITS.maxWords;

  const filteredWords = useMemo(() => {
    const q = searchTerm.trim().toLowerCase();
    const mapped = draftWords.map((word, index) => ({ word, index }));
    if (!q) return mapped;
    return mapped.filter(
      ({ word }) =>
        word.term.toLowerCase().includes(q) ||
        word.meaning.toLowerCase().includes(q) ||
        (word.phonetic ?? '').toLowerCase().includes(q),
    );
  }, [draftWords, searchTerm]);

  const csvMergePreview = useMemo(() => {
    if (!csvImport || csvImport.parsed.structuralError) return null;

    const existingKeys = new Set(draftWords.map((w) => normalizeTermKey(w.term)));
    const incomingWords = csvImport.parsed.words;

    if (csvImport.mode === 'replace') {
      const merged = incomingWords;
      const mergedBytes = estimateOfficialDeckDocumentBytes(deck.deckId, {
        name: deck.name,
        description: deck.description,
        category: deck.category,
        icon: deck.icon,
        color: deck.color,
        version: deck.version,
        visible: deck.visible,
        order: deck.order ?? 0,
        wordCount: merged.length,
        words: merged,
        createdAt: { seconds: 1700000000, nanoseconds: 0 },
        updatedAt: { seconds: 1700000000, nanoseconds: 0 },
        createdBy: deck.createdBy ?? 'admin-uid-placeholder',
        updatedBy: deck.updatedBy ?? 'admin-uid-placeholder',
      });
      return {
        merged,
        duplicateAgainstDeck: [] as string[],
        totalWordsAfter: merged.length,
        estimatedKiB: Math.ceil(mergedBytes / 1024),
        exceedsCount: merged.length > OFFICIAL_DECK_LIMITS.maxWords,
        exceedsSize: mergedBytes > FIRESTORE_PREFLIGHT_MAX_BYTES,
      };
    }

    // Chế độ nối thêm (mặc định): kiểm tra trùng term với danh sách hiện tại
    const duplicateAgainstDeck: string[] = [];
    const uniqueToAdd: OfficialDeckWordWrite[] = [];
    for (const w of incomingWords) {
      const key = normalizeTermKey(w.term);
      if (existingKeys.has(key)) {
        duplicateAgainstDeck.push(w.term);
      } else {
        uniqueToAdd.push(w);
      }
    }

    const merged = [...draftWords, ...uniqueToAdd];
    const mergedBytes = estimateOfficialDeckDocumentBytes(deck.deckId, {
      name: deck.name,
      description: deck.description,
      category: deck.category,
      icon: deck.icon,
      color: deck.color,
      version: deck.version,
      visible: deck.visible,
      order: deck.order ?? 0,
      wordCount: merged.length,
      words: merged,
      createdAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      createdBy: deck.createdBy ?? 'admin-uid-placeholder',
      updatedBy: deck.updatedBy ?? 'admin-uid-placeholder',
    });

    return {
      merged,
      duplicateAgainstDeck,
      totalWordsAfter: merged.length,
      estimatedKiB: Math.ceil(mergedBytes / 1024),
      exceedsCount: merged.length > OFFICIAL_DECK_LIMITS.maxWords,
      exceedsSize: mergedBytes > FIRESTORE_PREFLIGHT_MAX_BYTES,
    };
  }, [csvImport, deck, draftWords]);

  const unrepairableLegacy = deck.isLegacySchema && deck.canRepair === false;
  const writeDisabled = isDemo || saving || Boolean(unrepairableLegacy);

  function handleAddWord(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (writeDisabled) return;

    if (draftWords.length >= OFFICIAL_DECK_LIMITS.maxWords) {
      setAddError(
        `Mỗi Tổ chỉ chứa tối đa ${OFFICIAL_DECK_LIMITS.maxWords} từ. Hãy tách bớt sang Tổ khác.`,
      );
      return;
    }

    const checked = validateOfficialDeckWord(
      {
        term: addForm.term,
        meaning: addForm.meaning,
        phonetic: addForm.phonetic || null,
        example: addForm.example || null,
        note: addForm.note || null,
        status: addForm.status,
      },
      draftWords.length,
    );

    if (!checked.ok || !checked.value) {
      setAddError(checked.issues[0]?.message ?? 'Thông tin từ mới chưa hợp lệ.');
      return;
    }

    const newKey = normalizeTermKey(checked.value.term);
    if (draftWords.some((w) => normalizeTermKey(w.term) === newKey)) {
      setAddError(`Từ “${checked.value.term}” đã tồn tại trong Tổ này. Hãy kiểm tra lại.`);
      return;
    }

    setDraftWords((prev) => [...prev, checked.value!]);
    setAddForm(EMPTY_WORD_FORM);
    setAddError(null);
    setSaveValidationError(null);
  }

  function startEditWord(index: number) {
    if (writeDisabled) return;
    setEditingIndex(index);
    setEditForm(toWordForm(draftWords[index]));
    setEditError(null);
  }

  function handleCommitEditWord(index: number) {
    if (writeDisabled) return;

    const checked = validateOfficialDeckWord(
      {
        term: editForm.term,
        meaning: editForm.meaning,
        phonetic: editForm.phonetic || null,
        example: editForm.example || null,
        note: editForm.note || null,
        status: editForm.status,
      },
      index,
    );

    if (!checked.ok || !checked.value) {
      setEditError(checked.issues[0]?.message ?? 'Thông tin từ đang sửa chưa hợp lệ.');
      return;
    }

    const newKey = normalizeTermKey(checked.value.term);
    const hasDup = draftWords.some(
      (w, idx) => idx !== index && normalizeTermKey(w.term) === newKey,
    );
    if (hasDup) {
      setEditError(`Từ “${checked.value.term}” bị trùng với một từ khác trong Tổ.`);
      return;
    }

    setDraftWords((prev) => prev.map((item, idx) => (idx === index ? checked.value! : item)));
    setEditingIndex(null);
    setEditError(null);
    setSaveValidationError(null);
  }

  function handleDeleteWord(index: number) {
    if (writeDisabled) return;
    setDraftWords((prev) => prev.filter((_, idx) => idx !== index));
    if (editingIndex === index) {
      setEditingIndex(null);
      setEditError(null);
    } else if (editingIndex !== null && editingIndex > index) {
      setEditingIndex(editingIndex - 1);
    }
    setSaveValidationError(null);
  }

  async function handleSaveDraftWords() {
    if (writeDisabled) return;

    const validation = validateOfficialDeckWords(draftWords, {
      allowMissingOptionalFields: false,
    });
    if (!validation.ok) {
      setSaveValidationError(validation.issues[0]?.message ?? 'Danh sách từ chưa hợp lệ.');
      return;
    }
    if (isOverPreflightSize) {
      setSaveValidationError(
        `Dung lượng Tổ ước tính khoảng ${estimatedKiB} KiB, vượt ngưỡng an toàn ${limitKiB} KiB. Hãy tách bớt từ sang Tổ khác rồi lưu lại.`,
      );
      return;
    }

    setSaveValidationError(null);
    await onSaveWords(validation.words);
  }

  function handleCsvFileSelected(e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;

    if (file.size > MAX_CSV_FILE_BYTES) {
      setCsvImport({
        fileName: file.name,
        parsed: {
          words: [],
          skippedRows: 0,
          rowErrors: [],
          structuralError:
            'Tệp CSV vượt giới hạn 2 MiB. Hãy chia nhỏ tệp rồi thử nhập lại.',
          totalDataRows: 0,
        },
        mode: 'append',
      });
      return;
    }

    const reader = new FileReader();
    reader.onload = () => {
      const text = typeof reader.result === 'string' ? reader.result : '';
      const parsed = parseWordsCsv(text, file.size);
      setCsvImport({
        fileName: file.name,
        parsed,
        mode: 'append',
      });
    };
    reader.readAsText(file, 'utf-8');
  }

  async function handleConfirmCsvSave() {
    if (writeDisabled || !csvImport || !csvMergePreview) return;
    if (csvImport.parsed.structuralError) return;
    if (csvImport.parsed.words.length === 0) return;
    if (csvMergePreview.exceedsCount || csvMergePreview.exceedsSize) return;
    if (csvImport.mode === 'append' && csvMergePreview.duplicateAgainstDeck.length > 0) return;

    const ok = await onSaveWords(csvMergePreview.merged);
    if (ok) {
      setCsvImport(null);
    }
  }

  const canConfirmCsv = Boolean(
    !writeDisabled &&
      csvImport &&
      !csvImport.parsed.structuralError &&
      csvImport.parsed.words.length > 0 &&
      csvMergePreview &&
      !csvMergePreview.exceedsCount &&
      !csvMergePreview.exceedsSize &&
      (csvImport.mode === 'replace' || csvMergePreview.duplicateAgainstDeck.length === 0),
  );

  return (
    <div style={{ marginTop: 20, paddingTop: 16, borderTop: '1px solid var(--wn-border-row)' }}>
      <div className="top-bar" style={{ marginBottom: 12 }}>
        <div>
          <strong>
            Danh sách từ trong “{deck.name}” ({formatNumber(draftWords.length)}/
            {OFFICIAL_DECK_LIMITS.maxWords} từ)
          </strong>
          <div className="fl" style={{ marginTop: 6 }}>
            <span className={isOverWordCount ? 'pill danger' : 'chip'}>
              Số từ: {formatNumber(draftWords.length)} / {OFFICIAL_DECK_LIMITS.maxWords}
            </span>
            <span className={isOverPreflightSize ? 'pill danger' : 'chip'}>
              Ước tính: ~{formatNumber(estimatedKiB)} KiB / {limitKiB} KiB
            </span>
            {isDirty && <span className="pill egg">Có thay đổi chưa lưu</span>}
          </div>
        </div>

        <div className="fl">
          <input
            ref={fileInputRef}
            type="file"
            accept=".csv,text/csv"
            aria-label="Chọn tệp CSV để nhập từ"
            style={{ display: 'none' }}
            onChange={handleCsvFileSelected}
          />
          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => fileInputRef.current?.click()}
            disabled={saving}
          >
            <FileUp size={15} />
            Nhập CSV
          </button>

          {isDirty && (
            <button
              type="button"
              className="btn btn-ghost"
              onClick={() => {
                setDraftWords(baseWords);
                setEditingIndex(null);
                setSaveValidationError(null);
              }}
              disabled={saving}
            >
              <RotateCcw size={14} />
              Hoàn tác
            </button>
          )}

          <button
            type="button"
            className="btn"
            onClick={() => void handleSaveDraftWords()}
            disabled={writeDisabled || !isDirty || isOverWordCount || isOverPreflightSize}
          >
            <Save size={15} />
            {saving ? 'Đang lưu...' : 'Lưu danh sách từ'}
          </button>
        </div>
      </div>

      {hasConflict && (
        <div className="banner warn" role="alert" style={{ marginBottom: 12, flexDirection: 'column', gap: 8 }}>
          <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap' }}>
            <AlertTriangle size={16} style={{ flex: 'none', marginTop: 2 }} />
            <span>
              Danh sách từ của Tổ vừa thay đổi trên Firestore từ phiên khác. Bản nháp từ hiện tại vẫn được giữ lại.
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
                  Tải lại danh sách từ mới nhất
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

      {saveValidationError && (
        <div className="banner error" role="alert" style={{ marginBottom: 12 }}>
          <span>{saveValidationError}</span>
        </div>
      )}

      {/* Khu vực xem trước & xác nhận nhập CSV */}
      {csvImport && (
        <div
          className={`banner ${csvImport.parsed.structuralError ? 'error' : 'info'}`}
          style={{ marginBottom: 14, flexDirection: 'column', gap: 10 }}
        >
          <div className="top-bar" style={{ width: '100%' }}>
            <strong>Xem trước CSV: {csvImport.fileName}</strong>
            <button
              type="button"
              className="btn btn-ghost"
              onClick={() => setCsvImport(null)}
              disabled={saving}
            >
              <X size={14} />
              Hủy nhập CSV
            </button>
          </div>

          {csvImport.parsed.structuralError ? (
            <div>
              <strong>Không thể nhập tệp CSV này:</strong> {csvImport.parsed.structuralError}
            </div>
          ) : (
            <>
              <div>
                Đọc được <strong>{formatNumber(csvImport.parsed.words.length)}</strong> dòng hợp lệ
                {csvImport.parsed.rowErrors.length > 0
                  ? ` và ${formatNumber(csvImport.parsed.rowErrors.length)} dòng lỗi sẽ bị bỏ qua nếu bạn xác nhận nhập phần hợp lệ.`
                  : ' (0 dòng lỗi).'}
              </div>

              {csvImport.parsed.rowErrors.length > 0 && (
                <div
                  style={{
                    width: '100%',
                    maxHeight: 140,
                    overflowY: 'auto',
                    background: 'var(--wn-surface)',
                    border: '1px solid var(--wn-warn-border)',
                    borderRadius: 8,
                    padding: '8px 10px',
                    color: 'var(--wn-warn-text)',
                  }}
                >
                  <strong>Chi tiết dòng lỗi:</strong>
                  <ul style={{ margin: '6px 0 0', paddingLeft: 18 }}>
                    {csvImport.parsed.rowErrors.map((err, idx) => (
                      <li key={idx}>
                        Dòng {err.line}
                        {err.rawTerm ? ` (“${err.rawTerm}”)` : ''}: {err.reason}
                      </li>
                    ))}
                  </ul>
                </div>
              )}

              <div className="fl" role="radiogroup" aria-label="Chế độ nhập CSV">
                <label className="chip" style={{ cursor: 'pointer' }}>
                  <input
                    type="radio"
                    name="csv-import-mode"
                    value="append"
                    checked={csvImport.mode === 'append'}
                    onChange={() =>
                      setCsvImport((prev) => (prev ? { ...prev, mode: 'append' } : null))
                    }
                    disabled={saving}
                  />
                  <span>Nối thêm vào Tổ (mặc định)</span>
                </label>
                <label className="chip" style={{ cursor: 'pointer' }}>
                  <input
                    type="radio"
                    name="csv-import-mode"
                    value="replace"
                    checked={csvImport.mode === 'replace'}
                    onChange={() =>
                      setCsvImport((prev) => (prev ? { ...prev, mode: 'replace' } : null))
                    }
                    disabled={saving}
                  />
                  <span>Thay toàn bộ từ của Tổ</span>
                </label>
              </div>

              {csvMergePreview && (
                <div style={{ width: '100%', display: 'flex', flexDirection: 'column', gap: 6 }}>
                  <div>
                    Sau khi lưu: <strong>{formatNumber(csvMergePreview.totalWordsAfter)}</strong>/
                    {OFFICIAL_DECK_LIMITS.maxWords} từ · ước tính{' '}
                    <strong>~{formatNumber(csvMergePreview.estimatedKiB)} KiB</strong> / {limitKiB} KiB.
                  </div>

                  {csvImport.mode === 'append' && csvMergePreview.duplicateAgainstDeck.length > 0 && (
                    <div className="field-error">
                      Không thể nối thêm vì có {csvMergePreview.duplicateAgainstDeck.length} từ trùng với Tổ hiện tại:{' '}
                      {csvMergePreview.duplicateAgainstDeck.slice(0, 5).join(', ')}
                      {csvMergePreview.duplicateAgainstDeck.length > 5 ? '…' : ''}. Hãy loại từ trùng khỏi CSV hoặc chọn chế độ thay toàn bộ.
                    </div>
                  )}

                  {csvMergePreview.exceedsCount && (
                    <div className="field-error">
                      Tổng số từ sau khi gộp ({csvMergePreview.totalWordsAfter}) vượt giới hạn tối đa{' '}
                      {OFFICIAL_DECK_LIMITS.maxWords} từ mỗi Tổ. Hãy tách bớt sang Tổ khác.
                    </div>
                  )}

                  {csvMergePreview.exceedsSize && (
                    <div className="field-error">
                      Dung lượng ước tính sau khi gộp (~{csvMergePreview.estimatedKiB} KiB) vượt ngưỡng an toàn {limitKiB} KiB. Hãy giảm số từ hoặc rút ngắn nội dung.
                    </div>
                  )}
                </div>
              )}

              {csvImport.parsed.words.length > 0 && (
                <div style={{ width: '100%', fontSize: 12 }}>
                  <strong>Xem nhanh 3 dòng hợp lệ đầu tiên:</strong>
                  {csvImport.parsed.words.slice(0, 3).map((w, idx) => (
                    <div key={idx}>
                      • <strong>{w.term}</strong> — {w.meaning} {w.phonetic ?? ''}
                    </div>
                  ))}
                </div>
              )}

              <div className="fl">
                <button
                  type="button"
                  className="btn"
                  onClick={() => void handleConfirmCsvSave()}
                  disabled={!canConfirmCsv}
                >
                  <Check size={15} />
                  {saving
                    ? 'Đang lưu...'
                    : csvImport.parsed.rowErrors.length > 0
                      ? `Xác nhận nhập ${formatNumber(csvImport.parsed.words.length)} từ hợp lệ và lưu`
                      : `Xác nhận lưu ${formatNumber(csvImport.parsed.words.length)} từ`}
                </button>
                {isDemo && (
                  <span className="lbl">
                    Chế độ Xem thử chỉ cho phép kiểm tra tệp CSV, không ghi lên Firestore.
                  </span>
                )}
              </div>
            </>
          )}
        </div>
      )}

      {/* Form thêm từ mới vào bản nháp */}
      <form
        onSubmit={handleAddWord}
        style={{
          padding: 12,
          borderRadius: 'var(--wn-radius-sm)',
          background: 'var(--wn-surface-subtle)',
          border: '1px solid var(--wn-border-row)',
          marginBottom: 14,
          display: 'flex',
          flexDirection: 'column',
          gap: 10,
        }}
      >
        <div className="top-bar">
          <strong style={{ fontSize: 13 }}>Thêm từ mới vào bản nháp</strong>
          <span className="lbl" style={{ fontSize: 12 }}>
            Trạng thái mẫu chỉ để minh họa, không ảnh hưởng tiến độ học viên.
          </span>
        </div>

        <div
          style={{
            display: 'grid',
            gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))',
            gap: 8,
          }}
        >
          <input
            aria-label="Từ tiếng Anh mới"
            className="inp"
            placeholder="Từ tiếng Anh *"
            value={addForm.term}
            onChange={(e) => setAddForm((prev) => ({ ...prev, term: e.target.value }))}
            disabled={writeDisabled}
          />
          <input
            aria-label="Nghĩa tiếng Việt mới"
            className="inp"
            placeholder="Nghĩa tiếng Việt *"
            value={addForm.meaning}
            onChange={(e) => setAddForm((prev) => ({ ...prev, meaning: e.target.value }))}
            disabled={writeDisabled}
          />
          <input
            aria-label="Phiên âm mới"
            className="inp"
            placeholder="Phiên âm (tùy chọn)"
            value={addForm.phonetic}
            onChange={(e) => setAddForm((prev) => ({ ...prev, phonetic: e.target.value }))}
            disabled={writeDisabled}
          />
          <input
            aria-label="Câu ví dụ mới"
            className="inp"
            placeholder="Câu ví dụ (tùy chọn)"
            value={addForm.example}
            onChange={(e) => setAddForm((prev) => ({ ...prev, example: e.target.value }))}
            disabled={writeDisabled}
          />
          <input
            aria-label="Ghi chú mới"
            className="inp"
            placeholder="Ghi chú (tùy chọn)"
            value={addForm.note}
            onChange={(e) => setAddForm((prev) => ({ ...prev, note: e.target.value }))}
            disabled={writeDisabled}
          />
          <select
            aria-label="Trạng thái mẫu mới"
            className="sel"
            value={addForm.status}
            onChange={(e) =>
              setAddForm((prev) => ({ ...prev, status: e.target.value as WordStatusKey }))
            }
            disabled={writeDisabled}
          >
            {OFFICIAL_WORD_STATUSES.map((st) => (
              <option key={st} value={st}>
                {st}
              </option>
            ))}
          </select>
        </div>

        {addError && <div className="field-error">{addError}</div>}

        <div className="fl">
          <button type="submit" className="btn btn-secondary" disabled={writeDisabled}>
            <Plus size={15} />
            Thêm vào danh sách nháp
          </button>
        </div>
      </form>

      {/* Tìm kiếm trong Tổ */}
      {draftWords.length > 0 && (
        <div style={{ marginBottom: 10 }}>
          <input
            aria-label="Tìm từ trong Tổ"
            className="inp"
            style={{ width: '100%', maxWidth: 320 }}
            placeholder="Tìm theo từ, nghĩa hoặc phiên âm..."
            value={searchTerm}
            onChange={(e) => setSearchTerm(e.target.value)}
          />
        </div>
      )}

      {draftWords.length === 0 ? (
        <div className="lbl" style={{ padding: '12px 0' }}>
          Tổ này chưa có từ nào. Hãy thêm từ ở khung trên hoặc chọn “Nhập CSV”.
        </div>
      ) : filteredWords.length === 0 ? (
        <div className="lbl" style={{ padding: '12px 0' }}>
          Không tìm thấy từ khớp với “{searchTerm}”.
        </div>
      ) : (
        <div className="table-scroll">
          <table className="tbl">
            <thead>
              <tr>
                <th>Từ</th>
                <th>Nghĩa</th>
                <th>Phiên âm</th>
                <th>Trạng thái mẫu</th>
                <th>Thao tác</th>
              </tr>
            </thead>
            <tbody>
              {filteredWords.map(({ word, index }) => {
                const isEditing = editingIndex === index;
                if (isEditing) {
                  return (
                    <tr key={`edit-${index}`}>
                      <td colSpan={5} style={{ whiteSpace: 'normal' }}>
                        <div
                          style={{
                            display: 'grid',
                            gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))',
                            gap: 8,
                            marginBottom: 8,
                          }}
                        >
                          <input
                            aria-label="Sửa từ tiếng Anh"
                            className="inp"
                            value={editForm.term}
                            onChange={(e) =>
                              setEditForm((prev) => ({ ...prev, term: e.target.value }))
                            }
                            placeholder="Từ tiếng Anh *"
                            disabled={writeDisabled}
                          />
                          <input
                            aria-label="Sửa nghĩa tiếng Việt"
                            className="inp"
                            value={editForm.meaning}
                            onChange={(e) =>
                              setEditForm((prev) => ({ ...prev, meaning: e.target.value }))
                            }
                            placeholder="Nghĩa tiếng Việt *"
                            disabled={writeDisabled}
                          />
                          <input
                            aria-label="Sửa phiên âm"
                            className="inp"
                            value={editForm.phonetic}
                            onChange={(e) =>
                              setEditForm((prev) => ({ ...prev, phonetic: e.target.value }))
                            }
                            placeholder="Phiên âm"
                            disabled={writeDisabled}
                          />
                          <input
                            aria-label="Sửa câu ví dụ"
                            className="inp"
                            value={editForm.example}
                            onChange={(e) =>
                              setEditForm((prev) => ({ ...prev, example: e.target.value }))
                            }
                            placeholder="Câu ví dụ"
                            disabled={writeDisabled}
                          />
                          <input
                            aria-label="Sửa ghi chú"
                            className="inp"
                            value={editForm.note}
                            onChange={(e) =>
                              setEditForm((prev) => ({ ...prev, note: e.target.value }))
                            }
                            placeholder="Ghi chú"
                            disabled={writeDisabled}
                          />
                          <select
                            aria-label="Sửa trạng thái mẫu"
                            className="sel"
                            value={editForm.status}
                            onChange={(e) =>
                              setEditForm((prev) => ({
                                ...prev,
                                status: e.target.value as WordStatusKey,
                              }))
                            }
                            disabled={writeDisabled}
                          >
                            {OFFICIAL_WORD_STATUSES.map((st) => (
                              <option key={st} value={st}>
                                {st}
                              </option>
                            ))}
                          </select>
                        </div>
                        {editError && (
                          <div className="field-error" style={{ marginBottom: 8 }}>
                            {editError}
                          </div>
                        )}
                        <div className="fl">
                          <button
                            type="button"
                            className="btn btn-secondary"
                            onClick={() => handleCommitEditWord(index)}
                            disabled={writeDisabled}
                          >
                            <Check size={14} />
                            Cập nhật từ
                          </button>
                          <button
                            type="button"
                            className="btn btn-ghost"
                            onClick={() => {
                              setEditingIndex(null);
                              setEditError(null);
                            }}
                          >
                            Hủy
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                }

                return (
                  <tr key={`${word.term}-${index}`}>
                    <td>
                      <strong>{word.term}</strong>
                      {word.example && <div className="word-extra">“{word.example}”</div>}
                      {word.note && <div className="word-extra">Ghi chú: {word.note}</div>}
                    </td>
                    <td style={{ whiteSpace: 'normal', maxWidth: 260 }}>{word.meaning}</td>
                    <td className="muted-text">{word.phonetic ?? '—'}</td>
                    <td>
                      <StatusPill status={word.status} />
                    </td>
                    <td>
                      <div className="fl" style={{ gap: 4, flexWrap: 'nowrap' }}>
                        <button
                          type="button"
                          className="icon-btn"
                          aria-label={`Sửa từ ${word.term}`}
                          title="Sửa từ"
                          onClick={() => startEditWord(index)}
                          disabled={writeDisabled}
                        >
                          <Pencil size={15} />
                        </button>
                        <button
                          type="button"
                          className="icon-btn"
                          aria-label={`Xóa từ ${word.term}`}
                          title="Xóa từ"
                          onClick={() => handleDeleteWord(index)}
                          disabled={writeDisabled}
                        >
                          <Trash2 size={15} />
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
