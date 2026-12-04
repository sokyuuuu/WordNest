import { FirebaseError } from 'firebase/app';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { AdminContext } from '../types/models';

// In-memory mock Firestore store hỗ trợ transaction đọc trước ghi và kiểm thử cạnh tranh
interface MockStore {
  docs: Map<string, Record<string, unknown>>;
  nextTransactionError: unknown;
  readOrderLog: string[];
  writeOrderLog: string[];
  txCallCount: number;
  serverTimeTick: number;
}

const store: MockStore = {
  docs: new Map(),
  nextTransactionError: null,
  readOrderLog: [],
  writeOrderLog: [],
  txCallCount: 0,
  serverTimeTick: 1_700_000_000,
};

const SERVER_TS_SENTINEL = { __isServerTimestamp: true };

function materializeTimestamps(payload: Record<string, unknown>, tick: number): Record<string, unknown> {
  const copy: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(payload)) {
    if (v === SERVER_TS_SENTINEL) {
      copy[k] = { seconds: tick, nanoseconds: 123_000_000 };
    } else {
      copy[k] = v;
    }
  }
  return copy;
}

vi.mock('firebase/firestore', () => ({
  collection: (_db: unknown, name: string) => ({ __collection: name }),
  doc: (_db: unknown, col: string, id: string) => ({ path: `${col}/${id}`, id }),
  serverTimestamp: () => SERVER_TS_SENTINEL,
  getDocs: vi.fn(async (colRef: { __collection: string }) => {
    const prefix = `${colRef.__collection}/`;
    const docs = Array.from(store.docs.entries())
      .filter(([path]) => path.startsWith(prefix))
      .map(([path, data]) => ({
        id: path.slice(prefix.length),
        data: () => structuredClone(data),
      }));
    return { docs, empty: docs.length === 0, size: docs.length };
  }),
  runTransaction: vi.fn(async (_db: unknown, updateFn: (tx: unknown) => Promise<unknown>) => {
    store.txCallCount += 1;
    if (store.nextTransactionError) {
      const err = store.nextTransactionError;
      store.nextTransactionError = null;
      throw err;
    }

    const pendingWrites: Array<{ type: 'set' | 'delete'; path: string; data?: Record<string, unknown> }> = [];
    const tx = {
      get: async (ref: { path: string }) => {
        store.readOrderLog.push(ref.path);
        const raw = store.docs.get(ref.path);
        return {
          exists: () => raw !== undefined,
          data: () => (raw ? structuredClone(raw) : undefined),
        };
      },
      set: (ref: { path: string }, data: Record<string, unknown>) => {
        store.writeOrderLog.push(ref.path);
        pendingWrites.push({ type: 'set', path: ref.path, data });
      },
      delete: (ref: { path: string }) => {
        store.writeOrderLog.push(ref.path);
        pendingWrites.push({ type: 'delete', path: ref.path });
      },
    };

    const result = await updateFn(tx);

    // Commit nguyên tử chỉ khi toàn bộ callback thành công
    store.serverTimeTick += 10;
    const commitTick = store.serverTimeTick;
    for (const op of pendingWrites) {
      if (op.type === 'set' && op.data) {
        store.docs.set(op.path, materializeTimestamps(op.data, commitTick));
      } else if (op.type === 'delete') {
        store.docs.delete(op.path);
      }
    }

    return result;
  }),
}));

import {
  SEED_DECK_IDS,
  createAdminContext,
  createOfficialDeck,
  deleteOfficialDeck,
  listOfficialDecks,
  replaceOfficialDeckWords,
  seedOfficialDecks,
  setOfficialDeckVisible,
  updateOfficialDeckMetadata,
} from './officialDecksService';

const fakeDb = {} as AdminContext['db'];
const adminCtx: AdminContext = {
  db: fakeDb,
  uid: 'admin-uid-1',
  email: 'admin@wordnest.app',
  isDemo: false,
};

describe('officialDecksService (US2 Seed, US3 CRUD/Conflict, US4 Words/Quota)', () => {
  beforeEach(() => {
    store.docs.clear();
    store.nextTransactionError = null;
    store.readOrderLog = [];
    store.writeOrderLog = [];
    store.txCallCount = 0;
    store.serverTimeTick = 1_700_000_000;
  });

  it('blocks all write operations in demo mode or missing admin context (FR-012)', async () => {
    const demoCtx = createAdminContext(fakeDb, {
      uid: 'demo-uid',
      email: 'demo@wordnest.app',
      displayName: null,
      isDemo: true,
    });
    expect(demoCtx).toBeNull();

    const seedRes = await seedOfficialDecks(demoCtx);
    expect(seedRes.ok).toBe(false);
    if (!seedRes.ok) expect(seedRes.error.code).toBe('demo-blocked');

    const createRes = await createOfficialDeck(demoCtx, {
      name: 'Demo Deck',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      order: 1,
    });
    expect(createRes.ok).toBe(false);
    if (!createRes.ok) expect(createRes.error.code).toBe('demo-blocked');
    expect(store.docs.size).toBe(0);
  });

  it('US2: seeds 5 decks atomically, skips existing/edited/hidden decks on re-seed and concurrent calls', async () => {
    // 1. Kho trống -> tạo đủ 5 bộ mẫu thật
    const first = await seedOfficialDecks(adminCtx);
    expect(first.ok).toBe(true);
    if (first.ok) {
      expect(first.data.created).toBe(5);
      expect(first.data.skipped).toBe(0);
      expect(first.data.createdIds).toEqual([...SEED_DECK_IDS]);
    }
    expect(store.docs.size).toBe(5);

    // Chỉnh tay & ẩn 1 bộ trước khi seed lại
    const edited = store.docs.get('officialDecks/deck-basic')!;
    store.docs.set('officialDecks/deck-basic', {
      ...edited,
      name: 'Tên đã chỉnh tay',
      visible: false,
    });

    // 2. Chạy lại & đồng thời 2 lệnh seed -> không ghi đè, không tạo trùng
    const [r1, r2] = await Promise.all([seedOfficialDecks(adminCtx), seedOfficialDecks(adminCtx)]);
    expect(r1.ok && r2.ok).toBe(true);
    if (r1.ok) {
      expect(r1.data.created + r1.data.skipped).toBe(5);
      expect(r1.data.created).toBe(0);
      expect(r1.data.skipped).toBe(5);
    }
    const stillEdited = store.docs.get('officialDecks/deck-basic')!;
    expect(stillEdited.name).toBe('Tên đã chỉnh tay');
    expect(stillEdited.visible).toBe(false);
  });

  it('US2: atomic seed failure writes 0 partial documents and reports error', async () => {
    store.nextTransactionError = new FirebaseError('permission-denied', 'No admin claim');
    const res = await seedOfficialDecks(adminCtx);
    expect(res.ok).toBe(false);
    if (!res.ok) {
      expect(res.error.code).toBe('permission-denied');
    }
    expect(store.docs.size).toBe(0);
  });

  it('US3: creates draft deck with UUID, updates metadata, toggles visibility, detects revision conflict, and deletes', async () => {
    const created = await createOfficialDeck(adminCtx, {
      name: 'Giao tiếp công sở',
      description: 'Từ vựng văn phòng',
      category: 'TOEIC',
      icon: 'briefcase',
      color: 'teal',
      version: 'v1',
      order: 10,
    });
    expect(created.ok).toBe(true);
    if (!created.ok) return;

    const deckId = created.data.deckId;
    expect(deckId).not.toBe('Giao tiếp công sở');

    const listed1 = await listOfficialDecks(fakeDb, false);
    expect(listed1.ok).toBe(true);
    if (!listed1.ok) return;
    expect(listed1.data.decks).toHaveLength(1);
    const deck = listed1.data.decks[0];
    expect(deck.visible).toBe(false);
    expect(deck.updatedAtRevision).not.toBeNull();

    // Sửa metadata với đúng revision
    const updated = await updateOfficialDeckMetadata(
      adminCtx,
      deckId,
      {
        name: 'Giao tiếp văn phòng',
        description: 'Cập nhật mới',
        category: 'TOEIC',
        icon: 'briefcase',
        color: 'mint',
        version: 'v2',
        order: 2,
        visible: true,
      },
      deck.updatedAtRevision,
    );
    expect(updated.ok).toBe(true);

    // Thử sửa lại bằng revision cũ -> conflict, KHÔNG ghi đè im lặng
    const staleEdit = await setOfficialDeckVisible(adminCtx, deckId, false, deck.updatedAtRevision);
    expect(staleEdit.ok).toBe(false);
    if (!staleEdit.ok) {
      expect(staleEdit.error.code).toBe('conflict');
    }

    // Đọc revision mới rồi xóa thành công
    const listed2 = await listOfficialDecks(fakeDb, false);
    expect(listed2.ok).toBe(true);
    if (!listed2.ok) return;
    const latestRev = listed2.data.decks[0].updatedAtRevision;
    expect(listed2.data.decks[0].visible).toBe(true);

    const deleted = await deleteOfficialDeck(adminCtx, deckId, latestRev);
    expect(deleted.ok).toBe(true);
    expect(store.docs.size).toBe(0);
  });

  it('US3: repairs legacy deck missing createdAt/createdBy/order while rejecting corrupt non-Timestamp createdAt', async () => {
    store.docs.set('officialDecks/legacy-ok', {
      name: 'Tổ cũ',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      wordCount: 0,
      words: [],
    });

    const res = await updateOfficialDeckMetadata(
      adminCtx,
      'legacy-ok',
      {
        name: 'Tổ đã chuẩn hóa',
        description: 'Đủ schema',
        category: 'Cơ bản',
        icon: 'book',
        color: 'mint',
        version: 'v1',
        order: 5,
        visible: false,
      },
      null,
    );
    expect(res.ok).toBe(true);
    const saved = store.docs.get('officialDecks/legacy-ok')!;
    expect(saved.createdBy).toBe('admin-uid-1');
    expect(saved.createdAt).toBeDefined();

    store.docs.set('officialDecks/legacy-corrupt', {
      name: 'Tổ hỏng kiểu',
      createdAt: '2026-01-01T00:00:00Z',
      createdBy: 'old-admin',
      words: [],
      wordCount: 0,
    });
    const badRes = await updateOfficialDeckMetadata(
      adminCtx,
      'legacy-corrupt',
      {
        name: 'Cố sửa',
        description: '',
        category: 'Cơ bản',
        icon: 'book',
        color: 'mint',
        version: 'v1',
        order: 1,
        visible: false,
      },
      null,
    );
    expect(badRes.ok).toBe(false);
    if (!badRes.ok) expect(badRes.error.code).toBe('invalid-input');
  });

  it('US4: replaces words atomically with wordCount, blocks duplicates/512KiB, and distinguishes quota vs 1MiB server rejection (T044, T050)', async () => {
    const created = await createOfficialDeck(adminCtx, {
      name: 'IELTS Core',
      description: '',
      category: 'IELTS',
      icon: 'globe',
      color: 'yellow',
      version: 'v1',
      order: 1,
    });
    expect(created.ok).toBe(true);
    if (!created.ok) return;
    const deckId = created.data.deckId;

    const getRev = () => {
      const raw = store.docs.get(`officialDecks/${deckId}`)!;
      return raw.updatedAt as { seconds: number; nanoseconds: number };
    };

    // Ghi 2 từ hợp lệ -> cập nhật words + wordCount = 2 nguyên tử
    const saveOk = await replaceOfficialDeckWords(
      adminCtx,
      deckId,
      [
        { term: 'planet', meaning: 'hành tinh', phonetic: null, example: 'Earth is our home planet.', note: null, status: 'egg' },
        { term: 'orbit', meaning: 'quỹ đạo', phonetic: null, example: null, note: null, status: 'chick' },
      ],
      getRev(),
    );
    expect(saveOk.ok).toBe(true);
    expect(store.docs.get(`officialDecks/${deckId}`)?.wordCount).toBe(2);

    // Trùng term chuẩn NFC -> chặn trước transaction
    const dup = await replaceOfficialDeckWords(
      adminCtx,
      deckId,
      [
        { term: 'caf\u00E9', meaning: 'quán cà phê', phonetic: null, example: null, note: null, status: 'egg' },
        { term: 'CAFE\u0301', meaning: 'cà phê', phonetic: null, example: null, note: null, status: 'egg' },
      ],
      getRev(),
    );
    expect(dup.ok).toBe(false);
    if (!dup.ok) expect(dup.error.code).toBe('duplicate-term');
    expect(store.docs.get(`officialDecks/${deckId}`)?.wordCount).toBe(2);

    // 500 từ Unicode vượt preflight 512 KiB -> chặn trước ghi, giữ nguyên 2 từ cũ
    const heavyText = 'Nội dung tiếng Việt nhiều dấu kiểm thử ngưỡng 512 KiB. '.repeat(7).trim();
    const heavy500 = Array.from({ length: 500 }, (_, i) => ({
      term: `heavy-${i}`,
      meaning: heavyText,
      phonetic: `/hɛvi-${i}/`,
      example: heavyText,
      note: heavyText,
      status: 'egg' as const,
    }));
    const tooLargePreflight = await replaceOfficialDeckWords(adminCtx, deckId, heavy500, getRev());
    expect(tooLargePreflight.ok).toBe(false);
    if (!tooLargePreflight.ok) expect(tooLargePreflight.error.code).toBe('document-too-large');
    expect(store.docs.get(`officialDecks/${deckId}`)?.wordCount).toBe(2);

    // Server từ chối giới hạn cứng 1 MiB (invalid-argument maximum size) -> document-too-large
    store.nextTransactionError = new FirebaseError(
      'invalid-argument',
      'Document exceeds the maximum size of 1,048,576 bytes.',
    );
    const server1MiB = await replaceOfficialDeckWords(
      adminCtx,
      deckId,
      [{ term: 'one', meaning: 'một', phonetic: null, example: null, note: null, status: 'egg' }],
      getRev(),
    );
    expect(server1MiB.ok).toBe(false);
    if (!server1MiB.ok) expect(server1MiB.error.code).toBe('document-too-large');

    // Server báo resource-exhausted -> phân biệt rõ với document-too-large
    store.nextTransactionError = new FirebaseError('resource-exhausted', 'Quota exceeded.');
    const quotaErr = await replaceOfficialDeckWords(
      adminCtx,
      deckId,
      [{ term: 'one', meaning: 'một', phonetic: null, example: null, note: null, status: 'egg' }],
      getRev(),
    );
    expect(quotaErr.ok).toBe(false);
    if (!quotaErr.ok) {
      expect(quotaErr.error.code).toBe('resource-exhausted');
      expect(quotaErr.error.message).toContain('hạn mức');
    }
  });
});
