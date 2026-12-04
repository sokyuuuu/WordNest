import type {
  OfficialDeck,
  OfficialDeckCategory,
  OfficialDeckColor,
  OfficialDeckDiagnostic,
  OfficialDeckIcon,
  OfficialDeckMetadataInput,
  OfficialDeckRevision,
  OfficialDeckWord,
  OfficialDeckWordWrite,
  WordStatusKey,
} from '../types/models';
import {
  FIRESTORE_PREFLIGHT_MAX_BYTES,
  checkOfficialDeckPreflightSize,
} from './firestoreSize';
import { normalizeTimestamp } from './normalize';

export const OFFICIAL_DECK_CATEGORIES: readonly OfficialDeckCategory[] = [
  'Cơ bản',
  'IELTS',
  'TOEIC',
  'Chủ đề',
] as const;

export const OFFICIAL_DECK_ICONS: readonly OfficialDeckIcon[] = [
  'book',
  'plane',
  'globe',
  'bulb',
  'briefcase',
  'school',
  'code',
  'music',
  'favorite',
  'star',
] as const;

export const OFFICIAL_DECK_COLORS: readonly OfficialDeckColor[] = [
  'mint',
  'yellow',
  'grey',
  'pink',
  'teal',
] as const;

export const OFFICIAL_WORD_STATUSES: readonly WordStatusKey[] = [
  'egg',
  'chick',
  'bird',
] as const;

export const OFFICIAL_DECK_LIMITS = {
  maxNameLength: 100,
  maxDescriptionLength: 500,
  maxVersionLength: 32,
  minOrder: 0,
  maxOrder: 100_000,
  maxWords: 500,
  maxTermLength: 100,
  maxMeaningLength: 500,
  maxPhoneticLength: 100,
  maxExampleLength: 500,
  maxNoteLength: 500,
  preflightMaxBytes: FIRESTORE_PREFLIGHT_MAX_BYTES,
} as const;

export function unicodeLength(value: string): number {
  return Array.from(value).length;
}

/**
 * Khóa chống trùng từ trong một Tổ: trim -> chuẩn hóa NFC -> chữ thường.
 * Không thay đổi nội dung gốc đã trim khi lưu.
 */
export function normalizeTermKey(term: string): string {
  return term.trim().normalize('NFC').toLowerCase();
}

export function isOfficialDeckCategory(value: unknown): value is OfficialDeckCategory {
  return typeof value === 'string' && (OFFICIAL_DECK_CATEGORIES as readonly string[]).includes(value);
}

export function isOfficialDeckIcon(value: unknown): value is OfficialDeckIcon {
  return typeof value === 'string' && (OFFICIAL_DECK_ICONS as readonly string[]).includes(value);
}

export function isOfficialDeckColor(value: unknown): value is OfficialDeckColor {
  return typeof value === 'string' && (OFFICIAL_DECK_COLORS as readonly string[]).includes(value);
}

export function isOfficialWordStatus(value: unknown): value is WordStatusKey {
  return typeof value === 'string' && (OFFICIAL_WORD_STATUSES as readonly string[]).includes(value);
}

export interface ValidatedMetadata {
  name: string;
  description: string;
  category: OfficialDeckCategory;
  icon: OfficialDeckIcon;
  color: OfficialDeckColor;
  version: string;
  order: number;
  visible: boolean;
}

export interface MetadataValidationResult {
  ok: boolean;
  value?: ValidatedMetadata;
  fieldErrors: Record<string, string>;
}

export function validateOfficialDeckMetadata(
  input: Partial<OfficialDeckMetadataInput> & { visible?: unknown },
  options: { requireVisible?: boolean; defaultVisible?: boolean } = {},
): MetadataValidationResult {
  const fieldErrors: Record<string, string> = {};

  const rawName = typeof input.name === 'string' ? input.name.trim() : '';
  if (!rawName) {
    fieldErrors.name = 'Chưa nhập tên Tổ. Hãy nhập tên Tổ rồi lưu lại.';
  } else if (unicodeLength(rawName) > OFFICIAL_DECK_LIMITS.maxNameLength) {
    fieldErrors.name = `Tên Tổ tối đa ${OFFICIAL_DECK_LIMITS.maxNameLength} ký tự. Hãy rút ngắn rồi lưu lại.`;
  }

  const rawDescription = typeof input.description === 'string' ? input.description.trim() : '';
  if (input.description !== undefined && typeof input.description !== 'string') {
    fieldErrors.description = 'Mô tả Tổ phải là chuỗi văn bản hợp lệ.';
  } else if (unicodeLength(rawDescription) > OFFICIAL_DECK_LIMITS.maxDescriptionLength) {
    fieldErrors.description = `Mô tả Tổ tối đa ${OFFICIAL_DECK_LIMITS.maxDescriptionLength} ký tự. Hãy rút ngắn rồi lưu lại.`;
  }

  if (!isOfficialDeckCategory(input.category)) {
    fieldErrors.category = `Danh mục phải thuộc một trong các giá trị: ${OFFICIAL_DECK_CATEGORIES.join(', ')}.`;
  }

  if (!isOfficialDeckIcon(input.icon)) {
    fieldErrors.icon = 'Biểu tượng Tổ không nằm trong danh sách chuẩn. Hãy chọn lại biểu tượng.';
  }

  if (!isOfficialDeckColor(input.color)) {
    fieldErrors.color = 'Màu sắc Tổ không nằm trong danh sách chuẩn. Hãy chọn lại màu sắc.';
  }

  const rawVersion = typeof input.version === 'string' ? input.version.trim() : '';
  if (!rawVersion) {
    fieldErrors.version = 'Chưa nhập phiên bản nội dung (ví dụ v1). Hãy nhập rồi lưu lại.';
  } else if (unicodeLength(rawVersion) > OFFICIAL_DECK_LIMITS.maxVersionLength) {
    fieldErrors.version = `Phiên bản tối đa ${OFFICIAL_DECK_LIMITS.maxVersionLength} ký tự. Hãy rút ngắn rồi lưu lại.`;
  }

  const orderVal = input.order;
  if (
    typeof orderVal !== 'number' ||
    !Number.isInteger(orderVal) ||
    orderVal < OFFICIAL_DECK_LIMITS.minOrder ||
    orderVal > OFFICIAL_DECK_LIMITS.maxOrder
  ) {
    fieldErrors.order = `Thứ tự hiển thị phải là số nguyên từ ${OFFICIAL_DECK_LIMITS.minOrder} đến ${OFFICIAL_DECK_LIMITS.maxOrder}.`;
  }

  let resolvedVisible: boolean;
  if (typeof input.visible === 'boolean') {
    resolvedVisible = input.visible;
  } else if (input.visible === undefined && !options.requireVisible) {
    resolvedVisible = options.defaultVisible ?? false;
  } else {
    fieldErrors.visible = 'Trạng thái hiển thị phải là giá trị bật hoặc tắt rõ ràng.';
    resolvedVisible = false;
  }

  if (Object.keys(fieldErrors).length > 0) {
    return { ok: false, fieldErrors };
  }

  return {
    ok: true,
    fieldErrors: {},
    value: {
      name: rawName,
      description: rawDescription,
      category: input.category as OfficialDeckCategory,
      icon: input.icon as OfficialDeckIcon,
      color: input.color as OfficialDeckColor,
      version: rawVersion,
      order: orderVal as number,
      visible: resolvedVisible,
    },
  };
}

export interface WordValidationIssue {
  index: number;
  field: string;
  message: string;
  term?: string;
}

export interface WordValidationResult {
  ok: boolean;
  value?: OfficialDeckWordWrite;
  issues: WordValidationIssue[];
}

export function validateOfficialDeckWord(
  raw: unknown,
  index: number,
  options: { allowMissingOptionalFields?: boolean; defaultStatusWhenOmitted?: WordStatusKey } = {},
): WordValidationResult {
  const issues: WordValidationIssue[] = [];
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    return {
      ok: false,
      issues: [{ index, field: 'word', message: `Từ thứ ${index + 1} không đúng định dạng đối tượng.` }],
    };
  }

  const obj = raw as Record<string, unknown>;

  const term = typeof obj.term === 'string' ? obj.term.trim() : '';
  if (!term) {
    issues.push({
      index,
      field: 'term',
      message: `Từ thứ ${index + 1}: chưa nhập từ tiếng Anh.`,
    });
  } else if (unicodeLength(term) > OFFICIAL_DECK_LIMITS.maxTermLength) {
    issues.push({
      index,
      field: 'term',
      term,
      message: `Từ thứ ${index + 1} (“${term.slice(0, 24)}...”): từ tiếng Anh tối đa ${OFFICIAL_DECK_LIMITS.maxTermLength} ký tự.`,
    });
  }

  const meaning = typeof obj.meaning === 'string' ? obj.meaning.trim() : '';
  if (!meaning) {
    issues.push({
      index,
      field: 'meaning',
      term: term || undefined,
      message: `Từ thứ ${index + 1}: chưa nhập nghĩa tiếng Việt.`,
    });
  } else if (unicodeLength(meaning) > OFFICIAL_DECK_LIMITS.maxMeaningLength) {
    issues.push({
      index,
      field: 'meaning',
      term: term || undefined,
      message: `Từ thứ ${index + 1}: nghĩa tiếng Việt tối đa ${OFFICIAL_DECK_LIMITS.maxMeaningLength} ký tự.`,
    });
  }

  const normalizeOptionalField = (
    field: 'phonetic' | 'example' | 'note',
    label: string,
    maxLen: number,
  ): string | null => {
    const val = obj[field];
    if (val === null) return null;
    if (val === undefined) {
      if (options.allowMissingOptionalFields !== false) return null;
      issues.push({
        index,
        field,
        term: term || undefined,
        message: `Từ thứ ${index + 1}: thiếu trường ${label}.`,
      });
      return null;
    }
    if (typeof val !== 'string') {
      issues.push({
        index,
        field,
        term: term || undefined,
        message: `Từ thứ ${index + 1}: ${label} phải là chuỗi hoặc null.`,
      });
      return null;
    }
    const trimmed = val.trim();
    if (!trimmed) return null;
    if (unicodeLength(trimmed) > maxLen) {
      issues.push({
        index,
        field,
        term: term || undefined,
        message: `Từ thứ ${index + 1}: ${label} tối đa ${maxLen} ký tự.`,
      });
    }
    return trimmed;
  };

  const phonetic = normalizeOptionalField('phonetic', 'phiên âm', OFFICIAL_DECK_LIMITS.maxPhoneticLength);
  const example = normalizeOptionalField('example', 'câu ví dụ', OFFICIAL_DECK_LIMITS.maxExampleLength);
  const note = normalizeOptionalField('note', 'ghi chú', OFFICIAL_DECK_LIMITS.maxNoteLength);

  let resolvedStatus: WordStatusKey | null = null;
  if (obj.status === undefined && options.defaultStatusWhenOmitted) {
    resolvedStatus = options.defaultStatusWhenOmitted;
  } else if (isOfficialWordStatus(obj.status)) {
    resolvedStatus = obj.status;
  } else {
    issues.push({
      index,
      field: 'status',
      term: term || undefined,
      message: `Từ thứ ${index + 1}: trạng thái minh họa phải là egg, chick hoặc bird.`,
    });
  }

  if (issues.length > 0 || !resolvedStatus) {
    return { ok: false, issues };
  }

  return {
    ok: true,
    issues: [],
    value: {
      term,
      meaning,
      phonetic,
      example,
      note,
      status: resolvedStatus,
    },
  };
}

export interface WordsArrayValidationResult {
  ok: boolean;
  words: OfficialDeckWordWrite[];
  issues: WordValidationIssue[];
  duplicateKeys: string[];
}

export function validateOfficialDeckWords(
  rawWords: unknown,
  options: { allowMissingOptionalFields?: boolean; defaultStatusWhenOmitted?: WordStatusKey } = {},
): WordsArrayValidationResult {
  if (!Array.isArray(rawWords)) {
    return {
      ok: false,
      words: [],
      issues: [{ index: -1, field: 'words', message: 'Danh sách từ phải là một mảng hợp lệ.' }],
      duplicateKeys: [],
    };
  }

  const issues: WordValidationIssue[] = [];
  if (rawWords.length > OFFICIAL_DECK_LIMITS.maxWords) {
    issues.push({
      index: -1,
      field: 'words',
      message: `Mỗi Tổ chính thức chỉ chứa tối đa ${OFFICIAL_DECK_LIMITS.maxWords} từ (hiện có ${rawWords.length} từ). Hãy tách thành nhiều Tổ.`,
    });
  }

  const words: OfficialDeckWordWrite[] = [];
  const seenKeys = new Map<string, number>();
  const duplicateKeys: string[] = [];

  for (let i = 0; i < rawWords.length; i++) {
    const res = validateOfficialDeckWord(rawWords[i], i, options);
    if (!res.ok || !res.value) {
      issues.push(...res.issues);
      continue;
    }

    const key = normalizeTermKey(res.value.term);
    const firstIdx = seenKeys.get(key);
    if (firstIdx !== undefined) {
      duplicateKeys.push(key);
      issues.push({
        index: i,
        field: 'term',
        term: res.value.term,
        message: `Từ “${res.value.term}” ở vị trí ${i + 1} bị trùng với từ ở vị trí ${firstIdx + 1}. Hãy chỉnh hoặc bỏ bớt từ trùng.`,
      });
    } else {
      seenKeys.set(key, i);
    }

    words.push(res.value);
  }

  return {
    ok: issues.length === 0,
    words,
    issues,
    duplicateKeys,
  };
}

export interface FullDeckWriteValidationResult {
  ok: boolean;
  code?: 'invalid-input' | 'duplicate-term' | 'document-too-large';
  message?: string;
  fieldErrors: Record<string, string>;
  wordIssues: WordValidationIssue[];
  estimatedBytes?: number;
  metadata?: ValidatedMetadata;
  words?: OfficialDeckWordWrite[];
}

export function validateOfficialDeckForWrite(params: {
  deckId: string;
  metadata: Partial<OfficialDeckMetadataInput> & { visible?: unknown };
  words: OfficialDeckWord[] | unknown;
  uid: string;
  requireVisible?: boolean;
  defaultVisible?: boolean;
  defaultStatusWhenOmitted?: WordStatusKey;
}): FullDeckWriteValidationResult {
  const metaResult = validateOfficialDeckMetadata(params.metadata, {
    requireVisible: params.requireVisible,
    defaultVisible: params.defaultVisible,
  });
  const wordsResult = validateOfficialDeckWords(params.words, {
    allowMissingOptionalFields: true,
    defaultStatusWhenOmitted: params.defaultStatusWhenOmitted,
  });

  if (!metaResult.ok || !metaResult.value) {
    const firstMsg = Object.values(metaResult.fieldErrors)[0] ?? 'Thông tin Tổ chưa hợp lệ.';
    return {
      ok: false,
      code: 'invalid-input',
      message: firstMsg,
      fieldErrors: metaResult.fieldErrors,
      wordIssues: wordsResult.issues,
    };
  }

  if (!wordsResult.ok) {
    const hasDuplicateOnly =
      wordsResult.duplicateKeys.length > 0 &&
      wordsResult.issues.every((iss) => iss.message.includes('bị trùng'));
    return {
      ok: false,
      code: hasDuplicateOnly ? 'duplicate-term' : 'invalid-input',
      message: wordsResult.issues[0]?.message ?? 'Danh sách từ chưa hợp lệ.',
      fieldErrors: {},
      wordIssues: wordsResult.issues,
    };
  }

  const sizePayload = {
    name: metaResult.value.name,
    description: metaResult.value.description,
    category: metaResult.value.category,
    icon: metaResult.value.icon,
    color: metaResult.value.color,
    version: metaResult.value.version,
    visible: metaResult.value.visible,
    order: metaResult.value.order,
    wordCount: wordsResult.words.length,
    words: wordsResult.words,
    createdAt: { seconds: 1700000000, nanoseconds: 0 },
    updatedAt: { seconds: 1700000000, nanoseconds: 0 },
    createdBy: params.uid,
    updatedBy: params.uid,
  };

  const preflight = checkOfficialDeckPreflightSize(params.deckId, sizePayload);
  if (!preflight.ok) {
    const kb = Math.ceil(preflight.estimatedBytes / 1024);
    const limitKb = Math.floor(preflight.limitBytes / 1024);
    return {
      ok: false,
      code: 'document-too-large',
      message: `Dung lượng Tổ ước tính khoảng ${kb} KiB, vượt ngưỡng an toàn ${limitKb} KiB. Hãy tách bớt từ sang Tổ khác rồi lưu lại.`,
      fieldErrors: {},
      wordIssues: [],
      estimatedBytes: preflight.estimatedBytes,
    };
  }

  return {
    ok: true,
    fieldErrors: {},
    wordIssues: [],
    estimatedBytes: preflight.estimatedBytes,
    metadata: metaResult.value,
    words: wordsResult.words,
  };
}

export function extractFirestoreRevision(value: unknown): OfficialDeckRevision | null {
  if (!value || typeof value !== 'object') return null;
  const obj = value as Record<string, unknown>;
  if (typeof obj.seconds === 'number' && typeof obj.nanoseconds === 'number') {
    return { seconds: obj.seconds, nanoseconds: obj.nanoseconds };
  }
  return null;
}

export function revisionsEqual(
  a: OfficialDeckRevision | null | undefined,
  b: OfficialDeckRevision | null | undefined,
): boolean {
  if (!a && !b) return true;
  if (!a || !b) return false;
  return a.seconds === b.seconds && a.nanoseconds === b.nanoseconds;
}

export interface ParsedOfficialDeckResult {
  deck: OfficialDeck | null;
  diagnostic: OfficialDeckDiagnostic | null;
}

/**
 * Đọc document `officialDecks/{deckId}` từ Firestore cho Admin Panel.
 * - KHÔNG suy ra `visible = true` khi thiếu cờ `visible` (fail closed).
 * - Ghi nhận rõ lý do lỗi schema để Admin kiểm tra/sửa có xác nhận.
 */
export function parseOfficialDeckDoc(
  deckId: string,
  data: Record<string, unknown>,
): ParsedOfficialDeckResult {
  const reasons: string[] = [];
  let canRepair = true;

  const rawName = typeof data.name === 'string'
    ? data.name.trim()
    : typeof data.nameDeck === 'string'
      ? data.nameDeck.trim()
      : '';
  if (!rawName) {
    reasons.push('Thiếu tên Tổ (name).');
  } else if (typeof data.name !== 'string') {
    reasons.push('Dùng trường cũ nameDeck thay cho name.');
  }

  // Kiểm tra trường bất biến createdAt / createdBy nếu tồn tại mà sai kiểu → không thể tự sửa qua UI
  if (data.createdAt !== undefined && extractFirestoreRevision(data.createdAt) === null) {
    reasons.push('Trường createdAt có kiểu không phải Firestore Timestamp (cần xử lý quản trị ngoài UI).');
    canRepair = false;
  } else if (data.createdAt === undefined) {
    reasons.push('Thiếu trường createdAt.');
  }

  if (data.createdBy !== undefined && (typeof data.createdBy !== 'string' || !data.createdBy.trim())) {
    reasons.push('Trường createdBy sai kiểu dữ liệu (cần xử lý quản trị ngoài UI).');
    canRepair = false;
  } else if (data.createdBy === undefined) {
    reasons.push('Thiếu trường createdBy.');
  }

  if (data.updatedAt === undefined || extractFirestoreRevision(data.updatedAt) === null) {
    reasons.push('Thiếu hoặc sai kiểu trường updatedAt.');
  }
  if (typeof data.updatedBy !== 'string' || !data.updatedBy.trim()) {
    reasons.push('Thiếu trường updatedBy.');
  }

  if (typeof data.visible !== 'boolean') {
    reasons.push('Thiếu hoặc sai kiểu cờ visible (mặc định đang ẩn an toàn).');
  }

  if (
    typeof data.order !== 'number' ||
    !Number.isInteger(data.order) ||
    data.order < OFFICIAL_DECK_LIMITS.minOrder ||
    data.order > OFFICIAL_DECK_LIMITS.maxOrder
  ) {
    reasons.push('Thiếu hoặc sai kiểu thứ tự order.');
  }

  if (!isOfficialDeckCategory(data.category)) {
    reasons.push('Danh mục category không hợp lệ.');
  }
  if (!isOfficialDeckIcon(data.icon)) {
    reasons.push('Biểu tượng icon không nằm trong danh sách chuẩn.');
  }
  if (!isOfficialDeckColor(data.color)) {
    reasons.push('Màu sắc color không nằm trong danh sách chuẩn.');
  }
  if (typeof data.version !== 'string' || !data.version.trim()) {
    reasons.push('Thiếu phiên bản version.');
  }

  const rawWords = data.words;
  const wordsValidation = validateOfficialDeckWords(rawWords, {
    allowMissingOptionalFields: true,
  });
  if (!wordsValidation.ok) {
    reasons.push(...wordsValidation.issues.slice(0, 5).map((i) => i.message));
    if (wordsValidation.issues.length > 5) {
      reasons.push(`Còn ${wordsValidation.issues.length - 5} lỗi từ khác trong danh sách.`);
    }
  }

  const actualWordsCount = Array.isArray(rawWords) ? rawWords.length : 0;
  if (typeof data.wordCount !== 'number' || !Number.isInteger(data.wordCount) || data.wordCount !== actualWordsCount) {
    reasons.push(`wordCount (${String(data.wordCount)}) không khớp số từ thực tế (${actualWordsCount}).`);
  }

  // Nếu không có nổi cả tên lẫn mảng từ hợp lệ, chỉ báo diagnostic
  const diagnostic: OfficialDeckDiagnostic | null = reasons.length > 0
    ? {
        deckId,
        name: rawName || null,
        reasons,
        canRepair,
      }
    : null;

  const updatedAtRevision = extractFirestoreRevision(data.updatedAt);
  const updatedAtIso = normalizeTimestamp(data.updatedAt) ?? normalizeTimestamp(data.createdAt) ?? '';
  const createdAtIso = normalizeTimestamp(data.createdAt);

  // Vẫn dựng đối tượng OfficialDeck để Admin xem và sửa (visible fail-closed thành false khi thiếu)
  const deck: OfficialDeck = {
    deckId,
    name: rawName || `[Thiếu tên · ${deckId}]`,
    description: typeof data.description === 'string' ? data.description : '',
    category: isOfficialDeckCategory(data.category) ? data.category : 'Chủ đề',
    icon: typeof data.icon === 'string' && data.icon.trim() ? data.icon.trim() : 'book',
    color: typeof data.color === 'string' && data.color.trim() ? data.color.trim() : 'mint',
    version: typeof data.version === 'string' && data.version.trim() ? data.version.trim() : 'v1',
    visible: data.visible === true,
    order: typeof data.order === 'number' && Number.isInteger(data.order) && data.order >= 0 ? data.order : 0,
    wordCount: actualWordsCount,
    createdAt: createdAtIso,
    updatedAt: updatedAtIso,
    createdBy: typeof data.createdBy === 'string' ? data.createdBy : null,
    updatedBy: typeof data.updatedBy === 'string' ? data.updatedBy : null,
    updatedAtRevision,
    isLegacySchema: reasons.length > 0,
    diagnosticReasons: reasons.length > 0 ? reasons : undefined,
    canRepair,
    source: 'firestore',
    words: wordsValidation.words,
  };

  return { deck, diagnostic };
}
