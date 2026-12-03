import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
  type RulesTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  collection,
  collectionGroup,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  orderBy,
  query,
  serverTimestamp,
  setDoc,
  Timestamp,
  updateDoc,
  where,
} from 'firebase/firestore';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, '../../..');
const RULES_PATH = path.join(REPO_ROOT, 'firestore.rules');

const PROJECT_ID = 'demo-wordnest';

function buildValidDeckPayload(uid: string, overrides: Record<string, unknown> = {}) {
  const words = [
    {
      term: 'airport',
      meaning: 'Sân bay',
      phonetic: '/ˈeəpɔːt/',
      example: 'I go to the airport by bus.',
      note: null,
      status: 'egg',
    },
  ];
  return {
    name: 'Từ vựng cơ bản',
    description: '8 từ vựng quen thuộc',
    category: 'Cơ bản',
    icon: 'book',
    color: 'yellow',
    version: 'v1',
    visible: true,
    order: 1,
    wordCount: words.length,
    words,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    createdBy: uid,
    updatedBy: uid,
    ...overrides,
  };
}

function buildSeededDoc(uid: string, overrides: Record<string, unknown> = {}) {
  const ts = Timestamp.fromMillis(1_700_000_000_000);
  return {
    ...buildValidDeckPayload(uid),
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

let testEnv: RulesTestEnvironment;

beforeAll(async () => {
  const hostPort = (process.env.FIRESTORE_EMULATOR_HOST ?? '127.0.0.1:8080').split(':');
  const host = hostPort[0] || '127.0.0.1';
  const port = Number(hostPort[1] || 8080);

  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      host,
      port,
      rules: readFileSync(RULES_PATH, 'utf8'),
    },
  });
});

beforeEach(async () => {
  await testEnv.clearFirestore();
});

afterAll(async () => {
  await testEnv.cleanup();
});

describe('Firestore Rules – Official Decks Matrix (R01–R30)', () => {
  const adminDb = (uid = 'admin-1') =>
    testEnv.authenticatedContext(uid, { admin: true }).firestore();
  const userDb = (uid = 'user-1', claims: Record<string, unknown> = {}) =>
    testEnv.authenticatedContext(uid, claims).firestore();
  const anonDb = (uid = 'anon-1') =>
    testEnv.authenticatedContext(uid, { firebase: { sign_in_provider: 'anonymous' } }).firestore();
  const unauthDb = () => testEnv.unauthenticatedContext().firestore();

  // Canary bảo vệ: chắc chắn Rules thật đang chạy, không phải allow-all
  it('Canary: user thường bị chặn ghi officialDecks ngay trên Rules thật', async () => {
    await assertFails(
      setDoc(doc(userDb('user-canary'), 'officialDecks/canary'), buildValidDeckPayload('user-canary')),
    );
  });

  // --- Quyền (R01–R10) ---
  it('R01: admin claim=true list toàn kho (kể cả bộ ẩn và bộ thiếu visible)', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'officialDecks/d-vis'), buildSeededDoc('admin-1', { visible: true, order: 1 }));
      await setDoc(doc(db, 'officialDecks/d-hid'), buildSeededDoc('admin-1', { visible: false, order: 2 }));
      await setDoc(doc(db, 'officialDecks/d-legacy'), { name: 'Bộ cũ thiếu visible' });
    });

    const snap = await assertSucceeds(getDocs(collection(adminDb(), 'officialDecks')));
    expect(snap.size).toBe(3);
  });

  it('R02 & R03: user get visible=true được phép, user get visible=false bị từ chối', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'officialDecks/d-vis'), buildSeededDoc('admin-1', { visible: true }));
      await setDoc(doc(db, 'officialDecks/d-hid'), buildSeededDoc('admin-1', { visible: false }));
    });

    await assertSucceeds(getDoc(doc(userDb(), 'officialDecks/d-vis')));
    await assertFails(getDoc(doc(userDb(), 'officialDecks/d-hid')));
  });

  it('R04 & R05: user query where visible=true orderBy order được phép; query thiếu filter visible bị từ chối', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'officialDecks/d-1'), buildSeededDoc('admin-1', { visible: true, order: 1 }));
      await setDoc(doc(db, 'officialDecks/d-2'), buildSeededDoc('admin-1', { visible: false, order: 2 }));
    });

    const filtered = query(
      collection(userDb(), 'officialDecks'),
      where('visible', '==', true),
      orderBy('order', 'asc'),
    );
    const snap = await assertSucceeds(getDocs(filtered));
    expect(snap.docs.map((d) => d.id)).toEqual(['d-1']);

    await assertFails(getDocs(collection(userDb(), 'officialDecks')));
    await assertFails(getDocs(query(collection(userDb(), 'officialDecks'), orderBy('order', 'asc'))));
  });

  it('R06: user get document thiếu visible hoặc visible=null bị từ chối (fail closed)', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      const missingVisible = buildSeededDoc('admin-1');
      delete (missingVisible as Record<string, unknown>).visible;
      await setDoc(doc(db, 'officialDecks/d-no-vis'), missingVisible);
      await setDoc(doc(db, 'officialDecks/d-null-vis'), buildSeededDoc('admin-1', { visible: null }));
    });

    await assertFails(getDoc(doc(userDb(), 'officialDecks/d-no-vis')));
    await assertFails(getDoc(doc(userDb(), 'officialDecks/d-null-vis')));
  });

  it('R07: Firebase anonymous có token được đọc visible=true và bị chặn bộ ẩn/ghi', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'officialDecks/d-vis'), buildSeededDoc('admin-1', { visible: true }));
      await setDoc(doc(db, 'officialDecks/d-hid'), buildSeededDoc('admin-1', { visible: false }));
    });

    await assertSucceeds(getDoc(doc(anonDb(), 'officialDecks/d-vis')));
    await assertFails(getDoc(doc(anonDb(), 'officialDecks/d-hid')));
    await assertFails(setDoc(doc(anonDb(), 'officialDecks/d-new'), buildValidDeckPayload('anon-1')));
  });

  it('R08: chưa xác thực bị từ chối đọc và ghi mọi bộ', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), 'officialDecks/d-vis'), buildSeededDoc('admin-1', { visible: true }));
    });

    await assertFails(getDoc(doc(unauthDb(), 'officialDecks/d-vis')));
    await assertFails(
      getDocs(query(collection(unauthDb(), 'officialDecks'), where('visible', '==', true))),
    );
    await assertFails(setDoc(doc(unauthDb(), 'officialDecks/d-new'), buildValidDeckPayload('anon')));
  });

  it('R09: user thường bị từ chối create, update, sửa visible và delete', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), 'officialDecks/d-1'), buildSeededDoc('admin-1', { visible: true }));
    });

    await assertFails(setDoc(doc(userDb(), 'officialDecks/d-new'), buildValidDeckPayload('user-1')));
    await assertFails(updateDoc(doc(userDb(), 'officialDecks/d-1'), { visible: false }));
    await assertFails(deleteDoc(doc(userDb(), 'officialDecks/d-1')));
  });

  it('R10: claim admin=false hoặc tự ghi role=admin trong users/{uid} không có quyền admin', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), 'users/fake-admin'), { role: 'admin', admin: true });
    });

    const db = userDb('fake-admin', { admin: false });
    await assertFails(setDoc(doc(db, 'officialDecks/d-fake'), buildValidDeckPayload('fake-admin')));
    await assertFails(getDocs(collection(db, 'officialDecks')));
  });

  // --- Cấu trúc cấp bộ do Rules bảo đảm (R11–R24) ---
  it('R11: admin create đầy đủ hợp lệ với serverTimestamp và uid được phép', async () => {
    await assertSucceeds(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d-valid'), buildValidDeckPayload('admin-1')),
    );
  });

  it('R12: thiếu trường bắt buộc hoặc thêm trường ngoài allowlist bị từ chối', async () => {
    const missingDesc = buildValidDeckPayload('admin-1');
    delete (missingDesc as Record<string, unknown>).description;
    await assertFails(setDoc(doc(adminDb('admin-1'), 'officialDecks/d-missing'), missingDesc));

    const extraField = buildValidDeckPayload('admin-1', { schemaVersion: 2 });
    await assertFails(setDoc(doc(adminDb('admin-1'), 'officialDecks/d-extra'), extraField));
  });

  it('R13: name trống/quá 100, description quá 500, version trống/quá 32 bị từ chối', async () => {
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d1'), buildValidDeckPayload('admin-1', { name: '   ' })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d2'), buildValidDeckPayload('admin-1', { name: 'a'.repeat(101) })),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d3'),
        buildValidDeckPayload('admin-1', { description: 'b'.repeat(501) }),
      ),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d4'), buildValidDeckPayload('admin-1', { version: '  ' })),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d5'),
        buildValidDeckPayload('admin-1', { version: 'v'.repeat(33) }),
      ),
    );
  });

  it('R14: category, icon hoặc color ngoài enum bị từ chối', async () => {
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d1'), buildValidDeckPayload('admin-1', { category: 'Khác' })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d2'), buildValidDeckPayload('admin-1', { icon: 'rocket' })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d3'), buildValidDeckPayload('admin-1', { color: 'purple' })),
    );
  });

  it('R15: words không phải list hoặc wordCount không phải int bị từ chối', async () => {
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d1'),
        buildValidDeckPayload('admin-1', { words: {}, wordCount: 0 }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d2'),
        buildValidDeckPayload('admin-1', { wordCount: '1' }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d3'),
        buildValidDeckPayload('admin-1', { wordCount: 1.5 }),
      ),
    );
  });

  it('R16: words có 501 phần tử hoặc wordCount lệch words.size() bị từ chối', async () => {
    const words501 = Array.from({ length: 501 }, (_, i) => ({
      term: `w${i}`,
      meaning: `m${i}`,
      phonetic: null,
      example: null,
      note: null,
      status: 'egg',
    }));
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d501'),
        buildValidDeckPayload('admin-1', { words: words501, wordCount: 501 }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d-mismatch'),
        buildValidDeckPayload('admin-1', { wordCount: 99 }),
      ),
    );
  });

  it('R17: visible sai kiểu hoặc order âm / quá 100000 / không phải int bị từ chối', async () => {
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d1'), buildValidDeckPayload('admin-1', { visible: 'true' })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d2'), buildValidDeckPayload('admin-1', { order: -1 })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d3'), buildValidDeckPayload('admin-1', { order: 100_001 })),
    );
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d4'), buildValidDeckPayload('admin-1', { order: 1.5 })),
    );
  });

  it('R18: updatedBy khác uid hoặc updatedAt khác request.time bị từ chối', async () => {
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d1'),
        buildValidDeckPayload('admin-1', { updatedBy: 'admin-other' }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d2'),
        buildValidDeckPayload('admin-1', { updatedAt: Timestamp.fromMillis(1_700_000_000_000) }),
      ),
    );
  });

  it('R19: create với createdBy khác uid hoặc createdAt khác request.time bị từ chối', async () => {
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d1'),
        buildValidDeckPayload('admin-1', { createdBy: 'admin-other' }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-1'), 'officialDecks/d2'),
        buildValidDeckPayload('admin-1', { createdAt: Timestamp.fromMillis(1_700_000_000_000) }),
      ),
    );
  });

  it('R20: update thay đổi createdBy hoặc createdAt đã tồn tại bị từ chối', async () => {
    const origTs = Timestamp.fromMillis(1_700_000_000_000);
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(
        doc(ctx.firestore(), 'officialDecks/d-immut'),
        buildSeededDoc('admin-creator', { createdAt: origTs, createdBy: 'admin-creator' }),
      );
    });

    await assertFails(
      setDoc(
        doc(adminDb('admin-editor'), 'officialDecks/d-immut'),
        buildValidDeckPayload('admin-editor', {
          createdAt: origTs,
          createdBy: 'admin-editor', // cố đổi createdBy
        }),
      ),
    );
    await assertFails(
      setDoc(
        doc(adminDb('admin-editor'), 'officialDecks/d-immut'),
        buildValidDeckPayload('admin-editor', {
          createdAt: serverTimestamp(), // cố đổi createdAt
          createdBy: 'admin-creator',
        }),
      ),
    );
  });

  it('R21: update metadata hoặc words hợp lệ giữ nguyên createdAt/createdBy được phép', async () => {
    const origTs = Timestamp.fromMillis(1_700_000_000_000);
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(
        doc(ctx.firestore(), 'officialDecks/d-edit'),
        buildSeededDoc('admin-creator', { createdAt: origTs, createdBy: 'admin-creator' }),
      );
    });

    await assertSucceeds(
      setDoc(
        doc(adminDb('admin-editor'), 'officialDecks/d-edit'),
        buildValidDeckPayload('admin-editor', {
          name: 'Tên mới hợp lệ',
          visible: false,
          createdAt: origTs,
          createdBy: 'admin-creator',
          updatedBy: 'admin-editor',
          updatedAt: serverTimestamp(),
        }),
      ),
    );
  });

  it('R22: update legacy thiếu order/createdBy/createdAt thành post-image đủ được phép; sai kiểu createdAt bị từ chối', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'officialDecks/d-legacy-missing'), {
        name: 'Tổ legacy',
        description: 'Thiếu createdAt/createdBy/order',
        category: 'Cơ bản',
        icon: 'book',
        color: 'mint',
        version: 'v1',
        visible: false,
        wordCount: 0,
        words: [],
      });
      await setDoc(doc(db, 'officialDecks/d-legacy-bad-type'), {
        name: 'Tổ legacy sai kiểu',
        createdAt: '2026-01-01T00:00:00Z', // sai kiểu string
        createdBy: 'admin-1',
      });
    });

    await assertSucceeds(
      setDoc(
        doc(adminDb('admin-repair'), 'officialDecks/d-legacy-missing'),
        buildValidDeckPayload('admin-repair', {
          name: 'Tổ legacy đã chuẩn hóa',
          words: [],
          wordCount: 0,
          createdAt: serverTimestamp(),
          createdBy: 'admin-repair',
          updatedAt: serverTimestamp(),
          updatedBy: 'admin-repair',
        }),
      ),
    );

    await assertFails(
      setDoc(
        doc(adminDb('admin-repair'), 'officialDecks/d-legacy-bad-type'),
        buildValidDeckPayload('admin-repair', {
          createdAt: serverTimestamp(),
          createdBy: 'admin-1',
        }),
      ),
    );
  });

  it('R23: admin delete Tổ chính thức được phép', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), 'officialDecks/d-del'), buildSeededDoc('admin-1'));
    });

    await assertSucceeds(deleteDoc(doc(adminDb('admin-1'), 'officialDecks/d-del')));
  });

  it('R24: admin bị từ chối ghi subcollection officialDecks/{id}/words/{w}', async () => {
    await assertFails(
      setDoc(doc(adminDb('admin-1'), 'officialDecks/d-1/words/w-1'), {
        term: 'apple',
        meaning: 'Quả táo',
      }),
    );
  });

  // --- Hồi quy và giới hạn tin cậy (R25–R30) ---
  it('R25 & R26: chủ sở hữu đọc/ghi users/{uid}/decks & words; bị từ chối với users/{otherUid}', async () => {
    const db1 = userDb('u1');
    await assertSucceeds(setDoc(doc(db1, 'users/u1/decks/dk1'), { nameDeck: 'IELTS' }));
    await assertSucceeds(setDoc(doc(db1, 'users/u1/words/w1'), { term: 'apple' }));
    await assertSucceeds(getDoc(doc(db1, 'users/u1/decks/dk1')));

    const db2 = userDb('u2');
    await assertFails(getDoc(doc(db2, 'users/u1/decks/dk1')));
    await assertFails(setDoc(doc(db2, 'users/u1/words/w2'), { term: 'hack' }));
  });

  it('R27 & R28: admin đọc collectionGroup words & aiProxy nhưng bị từ chối ghi users/aiProxy', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'users/u1/words/w1'), { term: 'apple', deleted: false });
      await setDoc(doc(db, 'aiProxy/config'), { enabled: false });
      await setDoc(doc(db, 'aiProxyLogs/log1'), { uid: 'u1', outcome: 'success' });
    });

    const aDb = adminDb('admin-1');
    const cgSnap = await assertSucceeds(getDocs(collectionGroup(aDb, 'words')));
    expect(cgSnap.size).toBe(1);
    await assertSucceeds(getDoc(doc(aDb, 'aiProxy/config')));
    await assertSucceeds(getDoc(doc(aDb, 'aiProxyLogs/log1')));

    await assertFails(setDoc(doc(aDb, 'users/u1/decks/d-admin'), { nameDeck: 'No' }));
    await assertFails(setDoc(doc(aDb, 'aiProxy/config'), { enabled: true }));
  });

  it('R29: token mới đã gỡ claim admin bị từ chối ghi officialDecks', async () => {
    const revokedAdminDb = testEnv.authenticatedContext('ex-admin', { admin: false }).firestore();
    await assertFails(
      setDoc(doc(revokedAdminDb, 'officialDecks/d-revoked'), buildValidDeckPayload('ex-admin')),
    );
  });

  it('R30: ghi nhận giới hạn tin cậy – Rules chỉ kiểm envelope cấp bộ nên cho phép mảng có phần tử từ sai (client validator & DTO 005 chặn riêng)', async () => {
    // Theo contracts/rules-test-plan.md: KHÔNG đổi R30 thành deny khi chưa triển khai server validate toàn mảng bằng Functions.
    const invalidInnerWords = [
      { term: '', meaning: '', status: 'INVALID_STATUS' },
      { term: 'ok', meaning: 'ổn', status: 'egg' },
    ];
    await assertSucceeds(
      setDoc(
        doc(adminDb('admin-trusted'), 'officialDecks/d-r30-limit'),
        buildValidDeckPayload('admin-trusted', {
          words: invalidInnerWords,
          wordCount: invalidInnerWords.length,
        }),
      ),
    );
  });
});
