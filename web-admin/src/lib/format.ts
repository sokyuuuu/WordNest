import type { OfficialDeckWordWrite } from '../types/models';
import {
  OFFICIAL_DECK_LIMITS,
  normalizeTermKey,
  unicodeLength,
} from './officialDeckValidation';

export function formatNumber(n: number): string {
  return new Intl.NumberFormat('vi-VN').format(n);
}

export function formatShortUid(uid: string): string {
  if (uid.length <= 10) return uid;
  return `${uid.slice(0, 4)}…${uid.slice(-3)}`;
}

export function formatDateTimeVn(iso: string | null): string {
  if (!iso) return '—';
  const ts = Date.parse(iso);
  if (Number.isNaN(ts)) return iso;
  const d = new Date(ts);
  const dd = String(d.getDate()).padStart(2, '0');
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const yyyy = d.getFullYear();
  const hh = String(d.getHours()).padStart(2, '0');
  const min = String(d.getMinutes()).padStart(2, '0');
  return `${dd}/${mm}/${yyyy} ${hh}:${min}`;
}

export function formatDateVn(isoOrYmd: string | null): string {
  if (!isoOrYmd) return '—';
  const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(isoOrYmd.trim());
  if (match) {
    return `${match[3]}/${match[2]}/${match[1]}`;
  }
  const ts = Date.parse(isoOrYmd);
  if (Number.isNaN(ts)) return isoOrYmd;
  const d = new Date(ts);
  const dd = String(d.getDate()).padStart(2, '0');
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const yyyy = d.getFullYear();
  return `${dd}/${mm}/${yyyy}`;
}

export function formatTimeOnlyVn(iso: string | null): string {
  if (!iso) return '—';
  const ts = Date.parse(iso);
  if (Number.isNaN(ts)) return iso;
  const d = new Date(ts);
  return [d.getHours(), d.getMinutes(), d.getSeconds()]
    .map((n) => String(n).padStart(2, '0'))
    .join(':');
}

export type CanonicalDeckIcon =
  | 'book'
  | 'plane'
  | 'globe'
  | 'bulb'
  | 'briefcase'
  | 'school'
  | 'code'
  | 'music'
  | 'favorite'
  | 'star';

export const DECK_ICON_META: Record<CanonicalDeckIcon, { emoji: string; label: string }> = {
  book: { emoji: '📚', label: 'Sách' },
  plane: { emoji: '✈️', label: 'Du lịch' },
  globe: { emoji: '🌍', label: 'Thế giới' },
  bulb: { emoji: '💡', label: 'Ý tưởng' },
  briefcase: { emoji: '💼', label: 'Công việc' },
  school: { emoji: '🎓', label: 'Học tập' },
  code: { emoji: '💻', label: 'Lập trình' },
  music: { emoji: '🎵', label: 'Âm nhạc' },
  favorite: { emoji: '❤️', label: 'Yêu thích' },
  star: { emoji: '⭐', label: 'Nổi bật' },
};

const LEGACY_DECK_ICON_MAP: Record<string, CanonicalDeckIcon> = {
  book: 'book',
  sach: 'book',
  plane: 'plane',
  flight: 'plane',
  'may bay': 'plane',
  'du lich': 'plane',
  globe: 'globe',
  language: 'globe',
  'dia cau': 'globe',
  'qua cau': 'globe',
  'the gioi': 'globe',
  bulb: 'bulb',
  'bong den': 'bulb',
  'y tuong': 'bulb',
  briefcase: 'briefcase',
  work: 'briefcase',
  cap: 'briefcase',
  'cong viec': 'briefcase',
  school: 'school',
  'truong hoc': 'school',
  'hoc tap': 'school',
  code: 'code',
  'ma nguon': 'code',
  'lap trinh': 'code',
  'cong nghe': 'code',
  music: 'music',
  'am nhac': 'music',
  nhac: 'music',
  favorite: 'favorite',
  'yeu thich': 'favorite',
  'trai tim': 'favorite',
  star: 'star',
  'ngoi sao': 'star',
  sao: 'star',
  'noi bat': 'star',
};

function normalizeLookupKey(raw: string): string {
  return raw
    .trim()
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[_-]+/g, ' ')
    .replace(/\s+/g, ' ');
}

/**
 * Ánh xạ mã biểu tượng (gồm cả giá trị tiếng Việt cũ trong Firestore) về mã chuẩn Android `DeckStyle`.
 */
export function normalizeDeckIconKey(icon: string | null | undefined): CanonicalDeckIcon | null {
  if (!icon) return null;
  const key = normalizeLookupKey(icon);
  if (!key) return null;
  return LEGACY_DECK_ICON_MAP[key] ?? null;
}

export function deckIconEmoji(icon: string | null | undefined): string {
  const canonical = normalizeDeckIconKey(icon);
  return canonical ? DECK_ICON_META[canonical].emoji : '🪺';
}

export function deckIconLabel(icon: string | null | undefined): string {
  const canonical = normalizeDeckIconKey(icon);
  return canonical ? DECK_ICON_META[canonical].label : 'Mặc định';
}

export const DECK_COLOR_TOKENS: Record<string, { label: string; bg: string; border: string }> = {
  mint: { label: 'Xanh bạc hà', bg: '#E3F5ED', border: '#A8E0C9' },
  yellow: { label: 'Vàng ấm', bg: '#FFF5DA', border: '#F7D574' },
  grey: { label: 'Xám dịu', bg: '#EEF1F4', border: '#D6DCE2' },
  pink: { label: 'Hồng nhạt', bg: '#FCEBEB', border: '#F2B8B5' },
  teal: { label: 'Xanh biển', bg: '#E7F1FA', border: '#8EB8E0' },
};

export const MAX_CSV_FILE_BYTES = 2 * 1024 * 1024; // 2 MiB

export interface CsvRowError {
  line: number;
  reason: string;
  rawTerm?: string;
}

export interface CsvParseResult {
  words: OfficialDeckWordWrite[];
  skippedRows: number;
  rowErrors: CsvRowError[];
  structuralError: string | null;
  totalDataRows: number;
}

interface ParsedCsvRecord {
  startLine: number;
  cols: string[];
}

/**
 * Parser CSV theo bản ghi (state machine, T045):
 * - Hỗ trợ UTF-8 BOM, CRLF/LF, dấu phẩy trong ô trích dẫn, escaped quote (`""`) và ô chứa xuống dòng.
 * - Phát hiện lỗi cấu trúc toàn tệp: file > 2 MiB, dấu ngoặc kép chưa đóng, ký tự thừa sau ngoặc đóng,
 *   hoặc dòng có nhiều hơn 4 cột (`term, meaning, phonetic, example`).
 * - Mỗi dòng lỗi ghi rõ số dòng bắt đầu và lý do; không tự cắt chuỗi, không bỏ dữ liệu ngầm,
 *   không đọc `status`/quyền từ CSV (gán `note: null`, `status: 'egg'`).
 */
export function parseWordsCsv(csvText: string, fileSizeBytes?: number): CsvParseResult {
  const actualBytes =
    typeof fileSizeBytes === 'number'
      ? fileSizeBytes
      : new TextEncoder().encode(csvText).byteLength;

  if (actualBytes > MAX_CSV_FILE_BYTES) {
    return {
      words: [],
      skippedRows: 0,
      rowErrors: [],
      structuralError:
        'Tệp CSV vượt giới hạn 2 MiB. Hãy chia nhỏ tệp rồi thử nhập lại.',
      totalDataRows: 0,
    };
  }

  const text = csvText.replace(/^\uFEFF/, '');
  const records: ParsedCsvRecord[] = [];

  let currentField = '';
  let currentRow: string[] = [];
  let inQuotes = false;
  let fieldStart = true;
  let justClosedQuote = false;
  let lineNumber = 1;
  let recordStartLine = 1;

  for (let i = 0; i < text.length; i++) {
    const ch = text[i];

    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          currentField += '"';
          i += 1;
        } else {
          inQuotes = false;
          justClosedQuote = true;
        }
      } else {
        if (ch === '\r') {
          if (text[i + 1] === '\n') {
            currentField += '\n';
            i += 1;
          } else {
            currentField += '\n';
          }
          lineNumber += 1;
        } else if (ch === '\n') {
          currentField += '\n';
          lineNumber += 1;
        } else {
          currentField += ch;
        }
      }
      continue;
    }

    if (justClosedQuote) {
      if (ch === ',') {
        currentRow.push(currentField);
        currentField = '';
        fieldStart = true;
        justClosedQuote = false;
        continue;
      }
      if (ch === '\r' || ch === '\n') {
        if (ch === '\r' && text[i + 1] === '\n') {
          i += 1;
        }
        currentRow.push(currentField);
        records.push({ startLine: recordStartLine, cols: currentRow });
        currentRow = [];
        currentField = '';
        fieldStart = true;
        justClosedQuote = false;
        lineNumber += 1;
        recordStartLine = lineNumber;
        continue;
      }
      if (ch === ' ' || ch === '\t') {
        // Cho phép khoảng trắng sau dấu đóng ngoặc trước dấu phẩy/xuống dòng
        continue;
      }
      return {
        words: [],
        skippedRows: 0,
        rowErrors: [],
        structuralError: `Lỗi cấu trúc CSV tại dòng ${lineNumber}: có ký tự lạ ngay sau dấu ngoặc kép đóng. Hãy sửa lại định dạng trích dẫn trong tệp.`,
        totalDataRows: 0,
      };
    }

    if (fieldStart && ch === '"') {
      inQuotes = true;
      fieldStart = false;
      continue;
    }

    if (ch === '"') {
      return {
        words: [],
        skippedRows: 0,
        rowErrors: [],
        structuralError: `Lỗi cấu trúc CSV tại dòng ${lineNumber}: dấu ngoặc kép xuất hiện giữa ô chưa được trích dẫn.`,
        totalDataRows: 0,
      };
    }

    if (ch === ',') {
      currentRow.push(currentField);
      currentField = '';
      fieldStart = true;
      continue;
    }

    if (ch === '\r' || ch === '\n') {
      if (ch === '\r' && text[i + 1] === '\n') {
        i += 1;
      }
      currentRow.push(currentField);
      const isBlankRow = currentRow.length === 1 && currentRow[0].trim() === '';
      if (!isBlankRow) {
        records.push({ startLine: recordStartLine, cols: currentRow });
      }
      currentRow = [];
      currentField = '';
      fieldStart = true;
      lineNumber += 1;
      recordStartLine = lineNumber;
      continue;
    }

    if (fieldStart && (ch === ' ' || ch === '\t')) {
      // Giữ khoảng trắng đầu ô trừ khi ô bắt đầu bằng dấu ngoặc kép sau khoảng trắng
      const nextNonSpace = findNextNonSpaceInLine(text, i);
      if (nextNonSpace === '"') {
        continue;
      }
    }

    currentField += ch;
    fieldStart = false;
  }

  if (inQuotes) {
    return {
      words: [],
      skippedRows: 0,
      rowErrors: [],
      structuralError: `Lỗi cấu trúc CSV tại dòng ${recordStartLine}: dấu ngoặc kép mở nhưng chưa được đóng. Toàn bộ tệp bị từ chối.`,
      totalDataRows: 0,
    };
  }

  if (currentRow.length > 0 || currentField.trim().length > 0 || justClosedQuote) {
    currentRow.push(currentField);
    const isBlankRow = currentRow.length === 1 && currentRow[0].trim() === '';
    if (!isBlankRow) {
      records.push({ startLine: recordStartLine, cols: currentRow });
    }
  }

  // Kiểm tra lỗi cấu trúc > 4 cột trên mọi bản ghi
  for (const rec of records) {
    if (rec.cols.length > 4) {
      return {
        words: [],
        skippedRows: 0,
        rowErrors: [],
        structuralError: `Lỗi cấu trúc CSV tại dòng ${rec.startLine}: có ${rec.cols.length} cột (tối đa 4 cột: term, meaning, phonetic, example). Hãy kiểm tra dấu phẩy chưa trích dẫn.`,
        totalDataRows: 0,
      };
    }
  }

  const words: OfficialDeckWordWrite[] = [];
  const rowErrors: CsvRowError[] = [];
  const seenKeys = new Map<string, number>();
  let totalDataRows = 0;

  for (let i = 0; i < records.length; i++) {
    const rec = records[i];
    const term = (rec.cols[0] ?? '').trim();
    const meaning = (rec.cols[1] ?? '').trim();
    const phonetic = (rec.cols[2] ?? '').trim() || null;
    const example = (rec.cols[3] ?? '').trim() || null;

    // Header tùy chọn ở dòng đầu
    if (i === 0 && term.toLowerCase() === 'term' && meaning.toLowerCase() === 'meaning') {
      continue;
    }

    totalDataRows += 1;

    if (!term) {
      rowErrors.push({ line: rec.startLine, reason: 'Thiếu cột từ tiếng Anh (term).' });
      continue;
    }
    if (!meaning) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: 'Thiếu cột nghĩa tiếng Việt (meaning).',
      });
      continue;
    }
    if (unicodeLength(term) > OFFICIAL_DECK_LIMITS.maxTermLength) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: `Từ tiếng Anh dài quá ${OFFICIAL_DECK_LIMITS.maxTermLength} ký tự.`,
      });
      continue;
    }
    if (unicodeLength(meaning) > OFFICIAL_DECK_LIMITS.maxMeaningLength) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: `Nghĩa tiếng Việt dài quá ${OFFICIAL_DECK_LIMITS.maxMeaningLength} ký tự.`,
      });
      continue;
    }
    if (phonetic && unicodeLength(phonetic) > OFFICIAL_DECK_LIMITS.maxPhoneticLength) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: `Phiên âm dài quá ${OFFICIAL_DECK_LIMITS.maxPhoneticLength} ký tự.`,
      });
      continue;
    }
    if (example && unicodeLength(example) > OFFICIAL_DECK_LIMITS.maxExampleLength) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: `Câu ví dụ dài quá ${OFFICIAL_DECK_LIMITS.maxExampleLength} ký tự.`,
      });
      continue;
    }

    const key = normalizeTermKey(term);
    const dupLine = seenKeys.get(key);
    if (dupLine !== undefined) {
      rowErrors.push({
        line: rec.startLine,
        rawTerm: term,
        reason: `Trùng từ với dòng ${dupLine} trong cùng tệp CSV.`,
      });
      continue;
    }
    seenKeys.set(key, rec.startLine);

    words.push({
      term,
      meaning,
      phonetic,
      example,
      note: null,
      status: 'egg',
    });
  }

  return {
    words,
    skippedRows: rowErrors.length,
    rowErrors,
    structuralError: null,
    totalDataRows,
  };
}

function findNextNonSpaceInLine(text: string, fromIndex: number): string | null {
  for (let i = fromIndex; i < text.length; i++) {
    const c = text[i];
    if (c === ' ' || c === '\t') continue;
    if (c === '\r' || c === '\n') return null;
    return c;
  }
  return null;
}
