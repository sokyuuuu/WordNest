import {
  collection,
  doc,
  getDocs,
  runTransaction,
  serverTimestamp,
  type DocumentData,
  type Firestore,
} from 'firebase/firestore';
import { FirebaseError } from 'firebase/app';
import { APP_SEED_OFFICIAL_DECKS } from '../lib/demoData';
import {
  extractFirestoreRevision,
  parseOfficialDeckDoc,
  revisionsEqual,
  validateOfficialDeckForWrite,
  validateOfficialDeckMetadata,
  validateOfficialDeckWords,
} from '../lib/officialDeckValidation';
import type {
  AdminContext,
  OfficialDeck,
  OfficialDeckCreateInput,
  OfficialDeckDiagnostic,
  OfficialDeckMetadataInput,
  OfficialDeckRevision,
  OfficialDeckServiceError,
  OfficialDeckWord,
  OfficialDeckWordWrite,
  OfficialDecksListData,
  SeedOfficialDecksSummary,
  ServiceResult,
} from '../types/models';
import type { AdminUserSession } from './authService';

export const SEED_DECK_IDS = [
  'deck-basic',
  'deck-travel',
  'deck-ielts',
  'deck-it',
  'deck-birds',
] as const;

class ServiceSentinelError extends Error {
  readonly serviceError: OfficialDeckServiceError;

  constructor(serviceError: OfficialDeckServiceError) {
    super(serviceError.message);
    this.name = 'ServiceSentinelError';
    this.serviceError = serviceError;
  }
}

export function createAdminContext(
  db: Firestore | null | undefined,
  session: AdminUserSession | null | undefined,
): AdminContext | null {
  if (!db || !session || session.isDemo || !session.uid.trim()) {
    return null;
  }
  return {
    db,
    uid: session.uid,
    email: session.email,
    isDemo: false,
  };
}

function demoBlockedError(): ServiceResult<never> {
  return {
    ok: false,
    error: {
      code: 'demo-blocked',
      message: 'Đang ở chế độ Xem thử hoặc thiếu phiên admin thật. Hãy đăng nhập bằng tài khoản admin để lưu thay đổi.',
      retryable: false,
    },
  };
}

function assertWritableContext(ctx: AdminContext | null | undefined): ctx is AdminContext {
  return Boolean(ctx && !ctx.isDemo && ctx.db && ctx.uid && ctx.uid.trim().length > 0);
}

function generateOfficialDeckId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const rand = Math.random().toString(16).slice(2, 10);
  return `deck-${Date.now().toString(36)}-${rand}`;
}

export function mapOfficialDeckServiceError(error: unknown): OfficialDeckServiceError {
  if (error instanceof ServiceSentinelError) {
    return error.serviceError;
  }

  if (error instanceof FirebaseError) {
    const rawMsg = error.message ?? '';
    switch (error.code) {
      case 'permission-denied':
        return {
          code: 'permission-denied',
          message:
            'Firestore từ chối quyền thao tác Kho Tổ chính thức. Hãy kiểm tra tài khoản có custom claim admin: true (thử đăng xuất rồi đăng nhập lại) và đã triển khai firestore.rules mới.',
          retryable: false,
        };
      case 'unauthenticated':
        return {
          code: 'unauthenticated',
          message: 'Phiên đăng nhập quản trị đã hết hạn. Hãy đăng nhập lại để tiếp tục.',
          retryable: false,
        };
      case 'failed-precondition':
        return {
          code: 'failed-precondition',
          message:
            'Truy vấn cần chỉ mục (index) hoặc điều kiện tiên quyết trên Firestore. Hãy kiểm tra cấu hình firestore.indexes.json rồi thử lại.',
          retryable: false,
        };
      case 'unavailable':
        return {
          code: 'unavailable',
          message:
            'Không thể kết nối tới Firestore (mất mạng hoặc dịch vụ tạm gián đoạn). Bản nháp vẫn được giữ — hãy kiểm tra mạng rồi thử lại.',
          retryable: true,
        };
      case 'deadline-exceeded':
        return {
          code: 'deadline-exceeded',
          message:
            'Hết thời gian chờ kết nối tới Firestore. Bản nháp vẫn được giữ — hãy thử lại sau ít giây.',
          retryable: true,
        };
      case 'resource-exhausted':
        return {
          code: 'resource-exhausted',
          message:
            'Hệ thống đang chạm giới hạn hạn mức (quota) hoặc tài nguyên Firestore. Bản nháp vẫn được giữ — hãy thử lại sau hoặc kiểm tra hạn mức dự án.',
          retryable: true,
        };
      case 'invalid-argument': {
        const lower = rawMsg.toLowerCase();
        if (lower.includes('maximum size') || lower.includes('1,048,576') || lower.includes('exceeds the maximum')) {
          return {
            code: 'document-too-large',
            message:
              'Tài liệu Tổ vượt giới hạn cứng 1 MiB của Firestore. Bản nháp vẫn được giữ — hãy tách bớt từ sang Tổ khác rồi lưu lại.',
            retryable: false,
          };
        }
        return {
          code: 'invalid-input',
          message: `Dữ liệu gửi lên Firestore chưa hợp lệ (${rawMsg}). Hãy kiểm tra lại các trường rồi lưu lại.`,
          retryable: false,
        };
      }
      case 'not-found':
        return {
          code: 'not-found',
          message: 'Tổ này không còn tồn tại trên Firestore (có thể đã bị xóa bởi phiên khác). Hãy tải lại danh sách.',
          retryable: false,
        };
      case 'aborted':
        return {
          code: 'conflict',
          message: 'Tổ vừa bị thay đổi đồng thời bởi phiên khác. Bản nháp được giữ lại — hãy tải lại để đối chiếu trước khi lưu.',
          retryable: true,
        };
      default:
        return {
          code: 'unknown',
          message: `Lỗi Firestore (${error.code}): ${rawMsg || 'Không xác định'}. Hãy thử lại.`,
          retryable: true,
        };
    }
  }

  if (error instanceof Error && error.message) {
    return {
      code: 'unknown',
      message: error.message,
      retryable: true,
    };
  }

  return {
    code: 'unknown',
    message: 'Đã xảy ra lỗi không xác định khi thao tác Kho Tổ chính thức. Hãy thử lại.',
    retryable: true,
  };
}

function sortOfficialDecks(decks: OfficialDeck[]): OfficialDeck[] {
  return [...decks].sort((a, b) => {
    const orderDiff = (a.order ?? Number.MAX_SAFE_INTEGER) - (b.order ?? Number.MAX_SAFE_INTEGER);
    if (orderDiff !== 0) return orderDiff;
    return a.deckId.localeCompare(b.deckId);
  });
}

function resolveImmutableCreator(
  existingData: DocumentData,
  uid: string,
): { createdAt: unknown; createdBy: string } {
  let createdAt: unknown;
  if (existingData.createdAt !== undefined) {
    if (extractFirestoreRevision(existingData.createdAt) === null) {
      throw new ServiceSentinelError({
        code: 'invalid-input',
        message:
          'Trường createdAt của Tổ cũ có kiểu dữ liệu sai (không phải Timestamp). Cần xử lý quản trị ngoài giao diện để không phá vỡ quy tắc bất biến.',
        retryable: false,
      });
    }
    createdAt = existingData.createdAt;
  } else {
    createdAt = serverTimestamp();
  }

  let createdBy: string;
  if (existingData.createdBy !== undefined) {
    if (typeof existingData.createdBy !== 'string' || !existingData.createdBy.trim()) {
      throw new ServiceSentinelError({
        code: 'invalid-input',
        message:
          'Trường createdBy của Tổ cũ có kiểu dữ liệu sai. Cần xử lý quản trị ngoài giao diện để không phá vỡ quy tắc bất biến.',
        retryable: false,
      });
    }
    createdBy = existingData.createdBy;
  } else {
    createdBy = uid;
  }

  return { createdAt, createdBy };
}

function assertRevisionMatch(
  existingData: DocumentData,
  expectedUpdatedAt: OfficialDeckRevision | null | undefined,
): void {
  const currentRev = extractFirestoreRevision(existingData.updatedAt);
  if (!revisionsEqual(currentRev, expectedUpdatedAt)) {
    throw new ServiceSentinelError({
      code: 'conflict',
      message:
        'Dữ liệu Tổ đã được chỉnh sửa từ phiên admin khác. Bản nháp của bạn vẫn được giữ — hãy tải lại để xem bản mới nhất trước khi lưu.',
      retryable: false,
    });
  }
}

/**
 * Đọc toàn bộ Kho Tổ chính thức từ Firestore cho Admin Panel.
 * - Ở chế độ Xem thử: trả về bản xem trước 5 Tổ mẫu (`source: 'app-seed-preview'`), KHÔNG báo là đã lưu.
 * - Khi có lỗi quyền/mạng: trả Result lỗi rõ ràng, KHÔNG nuốt lỗi thành bộ mẫu.
 */
export async function listOfficialDecks(
  db: Firestore | null,
  isDemo: boolean,
): Promise<ServiceResult<OfficialDecksListData>> {
  if (isDemo) {
    const previewDecks: OfficialDeck[] = APP_SEED_OFFICIAL_DECKS.map((d, idx) => ({
      ...d,
      order: d.order ?? idx + 1,
      source: 'app-seed',
    }));
    return {
      ok: true,
      data: {
        decks: previewDecks,
        diagnostics: [],
        source: 'app-seed-preview',
      },
    };
  }

  if (!db) {
    return {
      ok: false,
      error: {
        code: 'unavailable',
        message: 'Chưa khởi tạo được kết nối Firestore. Hãy kiểm tra cấu hình Firebase rồi bấm Thử lại.',
        retryable: true,
      },
    };
  }

  try {
    const snap = await getDocs(collection(db, 'officialDecks'));
    const decks: OfficialDeck[] = [];
    const diagnostics: OfficialDeckDiagnostic[] = [];

    for (const docSnap of snap.docs) {
      const parsed = parseOfficialDeckDoc(docSnap.id, docSnap.data() as Record<string, unknown>);
      if (parsed.deck) {
        decks.push(parsed.deck);
      }
      if (parsed.diagnostic) {
        diagnostics.push(parsed.diagnostic);
      }
    }

    return {
      ok: true,
      data: {
        decks: sortOfficialDecks(decks),
        diagnostics,
        source: 'firestore',
      },
    };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Khởi tạo 5 Tổ mẫu thật lên Firestore trong một transaction nguyên tử (T032):
 * - Validate toàn bộ 5 bộ mẫu trước khi mở transaction.
 * - Đọc đủ 5 ID trước khi ghi bất kỳ bộ nào.
 * - Chỉ tạo những bộ chưa tồn tại; bộ đã tồn tại (kể cả ẩn hoặc đã sửa) được giữ nguyên vẹn.
 */
export async function seedOfficialDecks(
  ctx: AdminContext | null | undefined,
): Promise<ServiceResult<SeedOfficialDecksSummary>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  // Kiểm tra nguồn seed trước khi ghi — nếu sai thì dừng trước khi mở transaction
  const prepared: Array<{ deckId: string; payload: Record<string, unknown> }> = [];
  if (APP_SEED_OFFICIAL_DECKS.length !== SEED_DECK_IDS.length) {
    return {
      ok: false,
      error: {
        code: 'invalid-input',
        message: 'Nguồn dữ liệu mẫu không đủ đúng 5 Tổ theo đặc tả.',
        retryable: false,
      },
    };
  }

  for (let i = 0; i < APP_SEED_OFFICIAL_DECKS.length; i++) {
    const seedDeck = APP_SEED_OFFICIAL_DECKS[i];
    if (seedDeck.deckId !== SEED_DECK_IDS[i]) {
      return {
        ok: false,
        error: {
          code: 'invalid-input',
          message: `Mã Tổ mẫu tại vị trí ${i + 1} không khớp chuẩn (${seedDeck.deckId}).`,
          retryable: false,
        },
      };
    }

    const validated = validateOfficialDeckForWrite({
      deckId: seedDeck.deckId,
      metadata: {
        name: seedDeck.name,
        description: seedDeck.description,
        category: seedDeck.category,
        icon: seedDeck.icon as OfficialDeckMetadataInput['icon'],
        color: seedDeck.color as OfficialDeckMetadataInput['color'],
        version: 'v1',
        order: i + 1,
        visible: true,
      },
      words: seedDeck.words,
      uid: ctx.uid,
      requireVisible: true,
    });

    if (!validated.ok || !validated.metadata || !validated.words) {
      return {
        ok: false,
        error: {
          code: validated.code ?? 'invalid-input',
          message: `Nguồn mẫu “${seedDeck.name}” chưa hợp lệ: ${validated.message ?? 'Kiểm tra lại dữ liệu mẫu.'}`,
          retryable: false,
          fieldErrors: validated.fieldErrors,
        },
      };
    }

    prepared.push({
      deckId: seedDeck.deckId,
      payload: {
        name: validated.metadata.name,
        description: validated.metadata.description,
        category: validated.metadata.category,
        icon: validated.metadata.icon,
        color: validated.metadata.color,
        version: validated.metadata.version,
        visible: true,
        order: validated.metadata.order,
        wordCount: validated.words.length,
        words: validated.words,
        createdBy: ctx.uid,
        updatedBy: ctx.uid,
      },
    });
  }

  try {
    const summary = await runTransaction(ctx.db, async (tx) => {
      const refs = prepared.map((item) => doc(ctx.db, 'officialDecks', item.deckId));
      // Bắt buộc đọc toàn bộ 5 document trước khi ghi (Firestore transaction rule)
      const snaps = await Promise.all(refs.map((ref) => tx.get(ref)));

      const createdIds: string[] = [];
      const skippedIds: string[] = [];

      for (let i = 0; i < prepared.length; i++) {
        if (snaps[i].exists()) {
          skippedIds.push(prepared[i].deckId);
        } else {
          tx.set(refs[i], {
            ...prepared[i].payload,
            createdAt: serverTimestamp(),
            updatedAt: serverTimestamp(),
          });
          createdIds.push(prepared[i].deckId);
        }
      }

      return {
        created: createdIds.length,
        skipped: skippedIds.length,
        createdIds,
        skippedIds,
      };
    });

    return { ok: true, data: summary };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Tạo Tổ chính thức mới bằng UUID (mặc định nháp `visible: false`, không dùng tên làm ID).
 */
export async function createOfficialDeck(
  ctx: AdminContext | null | undefined,
  input: OfficialDeckCreateInput,
): Promise<ServiceResult<{ deckId: string }>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  const deckId = generateOfficialDeckId();
  const validated = validateOfficialDeckForWrite({
    deckId,
    metadata: {
      ...input,
      visible: typeof input.visible === 'boolean' ? input.visible : false,
    },
    words: input.words ?? [],
    uid: ctx.uid,
    requireVisible: true,
    defaultStatusWhenOmitted: 'egg',
  });

  if (!validated.ok || !validated.metadata || !validated.words) {
    return {
      ok: false,
      error: {
        code: validated.code ?? 'invalid-input',
        message: validated.message ?? 'Thông tin Tổ chưa hợp lệ.',
        retryable: false,
        fieldErrors: validated.fieldErrors,
      },
    };
  }

  const meta = validated.metadata;
  const words = validated.words;

  try {
    await runTransaction(ctx.db, async (tx) => {
      const ref = doc(ctx.db, 'officialDecks', deckId);
      const snap = await tx.get(ref);
      if (snap.exists()) {
        throw new ServiceSentinelError({
          code: 'conflict',
          message: 'Mã Tổ vừa tạo bị trùng ngẫu nhiên. Hãy bấm Tạo Tổ lại.',
          retryable: true,
        });
      }
      tx.set(ref, {
        name: meta.name,
        description: meta.description,
        category: meta.category,
        icon: meta.icon,
        color: meta.color,
        version: meta.version,
        visible: meta.visible,
        order: meta.order,
        wordCount: words.length,
        words,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
        createdBy: ctx.uid,
        updatedBy: ctx.uid,
      });
    });

    return { ok: true, data: { deckId } };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Cập nhật metadata Tổ (giữ nguyên `words`, hỗ trợ chuẩn hóa Tổ legacy có xác nhận, chống xung đột theo `expectedUpdatedAt`).
 */
export async function updateOfficialDeckMetadata(
  ctx: AdminContext | null | undefined,
  deckId: string,
  input: OfficialDeckMetadataInput,
  expectedUpdatedAt: OfficialDeckRevision | null | undefined,
): Promise<ServiceResult<void>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  const metaResult = validateOfficialDeckMetadata(input, { requireVisible: false });
  if (!metaResult.ok || !metaResult.value) {
    return {
      ok: false,
      error: {
        code: 'invalid-input',
        message: Object.values(metaResult.fieldErrors)[0] ?? 'Thông tin Tổ chưa hợp lệ.',
        retryable: false,
        fieldErrors: metaResult.fieldErrors,
      },
    };
  }

  try {
    await runTransaction(ctx.db, async (tx) => {
      const ref = doc(ctx.db, 'officialDecks', deckId);
      const snap = await tx.get(ref);
      if (!snap.exists()) {
        throw new ServiceSentinelError({
          code: 'not-found',
          message: 'Tổ này không còn tồn tại trên Firestore. Hãy tải lại danh sách.',
          retryable: false,
        });
      }

      const existing = snap.data();
      assertRevisionMatch(existing, expectedUpdatedAt);
      const creator = resolveImmutableCreator(existing, ctx.uid);

      const resolvedVisible =
        typeof input.visible === 'boolean'
          ? input.visible
          : typeof existing.visible === 'boolean'
            ? existing.visible
            : false;

      const existingWordsRaw = Array.isArray(existing.words) ? existing.words : [];
      const fullCheck = validateOfficialDeckForWrite({
        deckId,
        metadata: {
          ...metaResult.value!,
          visible: resolvedVisible,
        },
        words: existingWordsRaw,
        uid: ctx.uid,
        requireVisible: true,
      });

      if (!fullCheck.ok || !fullCheck.metadata || !fullCheck.words) {
        throw new ServiceSentinelError({
          code: fullCheck.code ?? 'invalid-input',
          message: fullCheck.message ?? 'Dữ liệu Tổ sau cập nhật chưa hợp lệ.',
          retryable: false,
          fieldErrors: fullCheck.fieldErrors,
        });
      }

      tx.set(ref, {
        name: fullCheck.metadata.name,
        description: fullCheck.metadata.description,
        category: fullCheck.metadata.category,
        icon: fullCheck.metadata.icon,
        color: fullCheck.metadata.color,
        version: fullCheck.metadata.version,
        visible: fullCheck.metadata.visible,
        order: fullCheck.metadata.order,
        wordCount: fullCheck.words.length,
        words: fullCheck.words,
        createdAt: creator.createdAt,
        updatedAt: serverTimestamp(),
        createdBy: creator.createdBy,
        updatedBy: ctx.uid,
      });
    });

    return { ok: true, data: undefined };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Bật/ẩn trạng thái hiển thị của Tổ trong transaction có kiểm tra revision.
 */
export async function setOfficialDeckVisible(
  ctx: AdminContext | null | undefined,
  deckId: string,
  visible: boolean,
  expectedUpdatedAt: OfficialDeckRevision | null | undefined,
): Promise<ServiceResult<void>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  if (typeof visible !== 'boolean') {
    return {
      ok: false,
      error: {
        code: 'invalid-input',
        message: 'Trạng thái hiển thị phải là giá trị bật hoặc tắt hợp lệ.',
        retryable: false,
      },
    };
  }

  try {
    await runTransaction(ctx.db, async (tx) => {
      const ref = doc(ctx.db, 'officialDecks', deckId);
      const snap = await tx.get(ref);
      if (!snap.exists()) {
        throw new ServiceSentinelError({
          code: 'not-found',
          message: 'Tổ này không còn tồn tại trên Firestore. Hãy tải lại danh sách.',
          retryable: false,
        });
      }

      const existing = snap.data();
      assertRevisionMatch(existing, expectedUpdatedAt);
      const creator = resolveImmutableCreator(existing, ctx.uid);

      const fullCheck = validateOfficialDeckForWrite({
        deckId,
        metadata: {
          name: typeof existing.name === 'string' ? existing.name : '',
          description: typeof existing.description === 'string' ? existing.description : '',
          category: existing.category,
          icon: existing.icon,
          color: existing.color,
          version: typeof existing.version === 'string' ? existing.version : '',
          order: existing.order,
          visible,
        },
        words: existing.words,
        uid: ctx.uid,
        requireVisible: true,
      });

      if (!fullCheck.ok || !fullCheck.metadata || !fullCheck.words) {
        throw new ServiceSentinelError({
          code: fullCheck.code ?? 'invalid-input',
          message:
            'Tổ này chưa đủ cấu trúc chuẩn để bật/ẩn trực tiếp. Hãy sửa và lưu thông tin Tổ đầy đủ trước.',
          retryable: false,
          fieldErrors: fullCheck.fieldErrors,
        });
      }

      tx.set(ref, {
        name: fullCheck.metadata.name,
        description: fullCheck.metadata.description,
        category: fullCheck.metadata.category,
        icon: fullCheck.metadata.icon,
        color: fullCheck.metadata.color,
        version: fullCheck.metadata.version,
        visible,
        order: fullCheck.metadata.order,
        wordCount: fullCheck.words.length,
        words: fullCheck.words,
        createdAt: creator.createdAt,
        updatedAt: serverTimestamp(),
        createdBy: creator.createdBy,
        updatedBy: ctx.uid,
      });
    });

    return { ok: true, data: undefined };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Xóa Tổ chính thức trong transaction có kiểm tra revision (UI bắt buộc xác nhận trước).
 */
export async function deleteOfficialDeck(
  ctx: AdminContext | null | undefined,
  deckId: string,
  expectedUpdatedAt: OfficialDeckRevision | null | undefined,
): Promise<ServiceResult<void>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  try {
    await runTransaction(ctx.db, async (tx) => {
      const ref = doc(ctx.db, 'officialDecks', deckId);
      const snap = await tx.get(ref);
      if (!snap.exists()) {
        throw new ServiceSentinelError({
          code: 'not-found',
          message: 'Tổ này đã bị xóa trước đó. Hãy tải lại danh sách.',
          retryable: false,
        });
      }
      const existing = snap.data();
      assertRevisionMatch(existing, expectedUpdatedAt);
      tx.delete(ref);
    });

    return { ok: true, data: undefined };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}

/**
 * Thay thế toàn bộ mảng `words` của Tổ trong một transaction nguyên tử cùng `wordCount`, `updatedAt`, `updatedBy` (T047).
 * Validate đầy đủ từng từ, chống trùng term NFC lowercase và kiểm preflight 512 KiB trước khi ghi; không bao giờ cắt chuỗi.
 */
export async function replaceOfficialDeckWords(
  ctx: AdminContext | null | undefined,
  deckId: string,
  words: OfficialDeckWord[],
  expectedUpdatedAt: OfficialDeckRevision | null | undefined,
): Promise<ServiceResult<{ wordCount: number; words: OfficialDeckWordWrite[] }>> {
  if (!assertWritableContext(ctx)) {
    return demoBlockedError();
  }

  const wordsCheck = validateOfficialDeckWords(words, {
    allowMissingOptionalFields: true,
    defaultStatusWhenOmitted: 'egg',
  });
  if (!wordsCheck.ok) {
    const isDuplicateOnly =
      wordsCheck.duplicateKeys.length > 0 &&
      wordsCheck.issues.every((iss) => iss.message.includes('bị trùng'));
    return {
      ok: false,
      error: {
        code: isDuplicateOnly ? 'duplicate-term' : 'invalid-input',
        message: wordsCheck.issues[0]?.message ?? 'Danh sách từ chưa hợp lệ.',
        retryable: false,
      },
    };
  }

  try {
    await runTransaction(ctx.db, async (tx) => {
      const ref = doc(ctx.db, 'officialDecks', deckId);
      const snap = await tx.get(ref);
      if (!snap.exists()) {
        throw new ServiceSentinelError({
          code: 'not-found',
          message: 'Tổ này không còn tồn tại trên Firestore. Hãy tải lại danh sách.',
          retryable: false,
        });
      }

      const existing = snap.data();
      assertRevisionMatch(existing, expectedUpdatedAt);
      const creator = resolveImmutableCreator(existing, ctx.uid);

      const fullCheck = validateOfficialDeckForWrite({
        deckId,
        metadata: {
          name: typeof existing.name === 'string' ? existing.name : '',
          description: typeof existing.description === 'string' ? existing.description : '',
          category: existing.category,
          icon: existing.icon,
          color: existing.color,
          version: typeof existing.version === 'string' ? existing.version : '',
          order: existing.order,
          visible: existing.visible,
        },
        words: wordsCheck.words,
        uid: ctx.uid,
        requireVisible: true,
      });

      if (!fullCheck.ok || !fullCheck.metadata || !fullCheck.words) {
        throw new ServiceSentinelError({
          code: fullCheck.code ?? 'invalid-input',
          message: fullCheck.message ?? 'Dữ liệu Tổ chưa hợp lệ để lưu danh sách từ.',
          retryable: false,
          fieldErrors: fullCheck.fieldErrors,
        });
      }

      tx.set(ref, {
        name: fullCheck.metadata.name,
        description: fullCheck.metadata.description,
        category: fullCheck.metadata.category,
        icon: fullCheck.metadata.icon,
        color: fullCheck.metadata.color,
        version: fullCheck.metadata.version,
        visible: fullCheck.metadata.visible,
        order: fullCheck.metadata.order,
        wordCount: fullCheck.words.length,
        words: fullCheck.words,
        createdAt: creator.createdAt,
        updatedAt: serverTimestamp(),
        createdBy: creator.createdBy,
        updatedBy: ctx.uid,
      });
    });

    return {
      ok: true,
      data: {
        wordCount: wordsCheck.words.length,
        words: wordsCheck.words,
      },
    };
  } catch (err) {
    return {
      ok: false,
      error: mapOfficialDeckServiceError(err),
    };
  }
}
