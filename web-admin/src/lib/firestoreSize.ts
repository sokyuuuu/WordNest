/**
 * Ước tính kích thước lưu trữ document trên Cloud Firestore (theo chuẩn UTF-8 + overhead tên trường/tài liệu/Timestamp).
 *
 * Lưu ý biên tin cậy (004 data-model & research R5):
 * - Ngưỡng preflight 512 KiB là chốt bảo vệ ở công cụ Admin tin cậy, KHÔNG phải đảm bảo phía Rules.
 * - Giới hạn cứng 1 MiB (1.048.576 byte) do máy chủ Firestore thực thi cuối cùng.
 */

export const FIRESTORE_PREFLIGHT_MAX_BYTES = 512 * 1024; // 512 KiB
export const FIRESTORE_HARD_LIMIT_BYTES = 1024 * 1024; // 1 MiB
const DOCUMENT_OVERHEAD_BYTES = 32;
const DOCUMENT_NAME_BASE_BYTES = 16;
const TIMESTAMP_BYTES = 8;
const NUMBER_BYTES = 8;
const SERVER_TIMESTAMP_MARGIN_BYTES = 32;

const utf8Encoder = new TextEncoder();

export function utf8ByteLength(value: string): number {
  return utf8Encoder.encode(value).byteLength;
}

function isTimestampLike(value: unknown): boolean {
  if (!value || typeof value !== 'object') return false;
  const obj = value as Record<string, unknown>;
  if (typeof obj.seconds === 'number' && typeof obj.nanoseconds === 'number') {
    return true;
  }
  if (typeof obj.toDate === 'function') {
    return true;
  }
  // Firestore FieldValue sentinel (ví dụ serverTimestamp())
  if (typeof obj._methodName === 'string' && obj._methodName.includes('Timestamp')) {
    return true;
  }
  return false;
}

export function estimateFirestoreValueBytes(value: unknown): number {
  if (value === null || value === undefined) return 1;
  if (typeof value === 'boolean') return 1;
  if (typeof value === 'number') return NUMBER_BYTES;
  if (typeof value === 'string') return utf8ByteLength(value) + 1;
  if (value instanceof Date || isTimestampLike(value)) return TIMESTAMP_BYTES;
  if (Array.isArray(value)) {
    let sum = 0;
    for (const item of value) {
      sum += estimateFirestoreValueBytes(item);
    }
    return sum;
  }
  if (typeof value === 'object') {
    let sum = 0;
    for (const [key, entryVal] of Object.entries(value as Record<string, unknown>)) {
      if (entryVal === undefined) continue;
      sum += utf8ByteLength(key) + 1 + estimateFirestoreValueBytes(entryVal);
    }
    return sum;
  }
  return 0;
}

export function estimateDocumentNameBytes(collectionPath: string, docId: string): number {
  const segments = [...collectionPath.split('/').filter(Boolean), docId].filter(Boolean);
  let bytes = DOCUMENT_NAME_BASE_BYTES;
  for (const seg of segments) {
    bytes += utf8ByteLength(seg) + 1;
  }
  return bytes;
}

export function estimateOfficialDeckDocumentBytes(
  deckId: string,
  payload: Record<string, unknown>,
): number {
  const nameBytes = estimateDocumentNameBytes('officialDecks', deckId || '00000000-0000-0000-0000-000000000000');
  const fieldsBytes = estimateFirestoreValueBytes(payload);
  return DOCUMENT_OVERHEAD_BYTES + nameBytes + fieldsBytes + SERVER_TIMESTAMP_MARGIN_BYTES;
}

export interface PreflightSizeResult {
  estimatedBytes: number;
  limitBytes: number;
  ok: boolean;
}

export function checkOfficialDeckPreflightSize(
  deckId: string,
  payload: Record<string, unknown>,
  limitBytes = FIRESTORE_PREFLIGHT_MAX_BYTES,
): PreflightSizeResult {
  const estimatedBytes = estimateOfficialDeckDocumentBytes(deckId, payload);
  return {
    estimatedBytes,
    limitBytes,
    ok: estimatedBytes <= limitBytes,
  };
}
