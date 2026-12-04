import {
  collection,
  collectionGroup,
  doc,
  getDoc,
  getDocs,
  limit,
  orderBy,
  query,
  type Firestore,
} from 'firebase/firestore';
import { FirebaseError } from 'firebase/app';
import {
  aggregateAdminData,
  normalizeNumber,
  normalizeString,
  normalizeTimestamp,
  normalizeUserProfileDoc,
  type RawDocumentInput,
} from '../lib/normalize';
import { APP_SEED_OFFICIAL_DECKS, buildDemoAiProxyData, buildDemoDataset } from '../lib/demoData';
import { parseOfficialDeckDoc } from '../lib/officialDeckValidation';
import type {
  AdminDataset,
  AiProxyDashboardData,
  AiProxyLog,
  OfficialDeck,
  OfficialDeckDiagnostic,
  OfficialDecksListData,
  UserDetailData,
  UserProfile,
} from '../types/models';

export function mapFirestoreErrorMessage(error: unknown): string {
  if (error instanceof FirebaseError) {
    if (error.code === 'permission-denied') {
      return 'Firestore từ chối quyền truy cập. Hãy kiểm tra tài khoản đã có custom claim admin: true (thử đăng xuất rồi đăng nhập lại) và đã triển khai firestore.rules mới.';
    }
    if (error.code === 'failed-precondition') {
      return 'Truy vấn cần chỉ mục (index) trên Firestore. Hãy triển khai firestore.indexes.json (firebase deploy --only firestore:indexes) rồi thử lại.';
    }
    if (error.code === 'unavailable') {
      return 'Không thể kết nối tới Firestore. Hãy kiểm tra kết nối mạng rồi bấm Thử lại.';
    }
    return `Không thể đọc dữ liệu Firestore (${error.code}): ${error.message}. Hãy thử tải lại trang hoặc kiểm tra cấu hình Firebase.`;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return 'Đã xảy ra lỗi không xác định khi tải dữ liệu. Hãy bấm Thử lại hoặc kiểm tra kết nối mạng.';
}

/**
 * Đọc toàn bộ người dùng, Tổ và từ vựng theo chế độ CHỈ ĐỌC (giai đoạn đầu không ghi dữ liệu).
 * Dùng `collectionGroup('decks')` và `collectionGroup('words')` để phát hiện cả người dùng chưa có document profile `users/{uid}`.
 */
export async function fetchAdminDataset(
  db: Firestore | null,
  isDemo: boolean,
): Promise<AdminDataset> {
  if (isDemo || !db) {
    return buildDemoDataset();
  }

  const [usersSnap, decksSnap, wordsSnap] = await Promise.all([
    getDocs(collection(db, 'users')),
    getDocs(collectionGroup(db, 'decks')),
    getDocs(collectionGroup(db, 'words')),
  ]);

  const profiles: UserProfile[] = usersSnap.docs.map((snap) =>
    normalizeUserProfileDoc(snap.id, snap.data() as Record<string, unknown>),
  );

  const rawDecks: RawDocumentInput[] = decksSnap.docs.map((snap) => ({
    id: snap.id,
    path: snap.ref.path,
    data: snap.data() as Record<string, unknown>,
  }));

  const rawWords: RawDocumentInput[] = wordsSnap.docs.map((snap) => ({
    id: snap.id,
    path: snap.ref.path,
    data: snap.data() as Record<string, unknown>,
  }));

  const aggregated = aggregateAdminData({ profiles, rawDecks, rawWords });

  return {
    ...aggregated,
    fetchedAt: new Date().toISOString(),
    source: 'firestore',
  };
}

/**
 * Đọc trực tiếp dữ liệu của một người dùng theo `uid` (chỉ đọc).
 * Hỗ trợ đọc cả `users/{uid}/words` (hiện tại) lẫn `users/{uid}/decks/{deckId}/words` (cũ, nếu có).
 */
export async function fetchUserDetail(
  db: Firestore | null,
  uid: string,
  isDemo: boolean,
): Promise<UserDetailData | null> {
  if (isDemo || !db) {
    const demo = buildDemoDataset();
    const summary = demo.users.find((u) => u.uid === uid);
    if (!summary) return null;
    return {
      summary,
      decks: demo.decksByUser[uid] ?? [],
      words: demo.wordsByUser[uid] ?? [],
      skippedJunkDecks: 0,
      skippedJunkWords: 0,
      fetchedAt: demo.fetchedAt,
      source: 'demo',
    };
  }

  const [profileSnap, decksSnap, wordsSnap] = await Promise.all([
    getDoc(doc(db, 'users', uid)),
    getDocs(collection(db, 'users', uid, 'decks')),
    getDocs(collection(db, 'users', uid, 'words')),
  ]);

  const profiles: UserProfile[] = profileSnap.exists()
    ? [normalizeUserProfileDoc(profileSnap.id, profileSnap.data() as Record<string, unknown>)]
    : [];

  const rawDecks: RawDocumentInput[] = decksSnap.docs.map((snap) => ({
    id: snap.id,
    path: snap.ref.path,
    data: snap.data() as Record<string, unknown>,
  }));

  const rawWords: RawDocumentInput[] = wordsSnap.docs.map((snap) => ({
    id: snap.id,
    path: snap.ref.path,
    data: snap.data() as Record<string, unknown>,
  }));

  // Fallback đọc schema lồng cũ `users/{uid}/decks/{deckId}/words` nếu `users/{uid}/words` trống.
  if (rawWords.length === 0 && rawDecks.length > 0) {
    const nestedSnaps = await Promise.all(
      rawDecks.map((d) => getDocs(collection(db, 'users', uid, 'decks', d.id, 'words'))),
    );
    for (const snap of nestedSnaps) {
      for (const wordDoc of snap.docs) {
        rawWords.push({
          id: wordDoc.id,
          path: wordDoc.ref.path,
          data: wordDoc.data() as Record<string, unknown>,
        });
      }
    }
  }

  if (profiles.length === 0 && rawDecks.length === 0 && rawWords.length === 0) {
    return null;
  }

  const aggregated = aggregateAdminData({ profiles, rawDecks, rawWords });
  const summary = aggregated.users.find((u) => u.uid === uid) ?? {
    uid,
    email: profiles[0]?.email ?? null,
    displayName: profiles[0]?.displayName ?? null,
    hasProfile: Boolean(profiles[0]?.email || profiles[0]?.displayName),
    deckCount: 0,
    wordCount: 0,
    dueTodayCount: 0,
    eggCount: 0,
    chickCount: 0,
    birdCount: 0,
    lastSyncedAt: profiles[0]?.updatedAt ?? profiles[0]?.createdAt ?? null,
  };

  return {
    summary,
    decks: aggregated.decksByUser[uid] ?? [],
    words: aggregated.wordsByUser[uid] ?? [],
    skippedJunkDecks: aggregated.stats.skippedJunkDecks,
    skippedJunkWords: aggregated.stats.skippedJunkWords,
    fetchedAt: new Date().toISOString(),
    source: 'firestore',
  };
}

/**
 * Đọc `officialDecks` trên Firestore cho Admin Panel (T016):
 * - Chế độ Xem thử trả bản xem trước 5 Tổ mẫu (`source: 'app-seed-preview'`), KHÔNG báo là dữ liệu đã lưu.
 * - Khi đọc thật: phân biệt kho rỗng, lỗi quyền/mạng (ném lỗi để UI hiện banner + Thử lại, KHÔNG nuốt lỗi thành bộ mẫu)
 *   và ghi nhận diagnostics cho document lỗi/legacy.
 */
export async function fetchOfficialDecks(
  db: Firestore | null,
  isDemo: boolean,
): Promise<OfficialDecksListData> {
  if (isDemo) {
    const previewDecks: OfficialDeck[] = APP_SEED_OFFICIAL_DECKS.map((d, idx) => ({
      ...d,
      order: d.order ?? idx + 1,
      source: 'app-seed',
    }));
    return { decks: previewDecks, diagnostics: [], source: 'app-seed-preview' };
  }

  if (!db) {
    throw new Error('Chưa kết nối được tới Firestore. Hãy kiểm tra cấu hình Firebase rồi bấm Thử lại.');
  }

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

  decks.sort((a, b) => {
    const orderDiff = (a.order ?? Number.MAX_SAFE_INTEGER) - (b.order ?? Number.MAX_SAFE_INTEGER);
    if (orderDiff !== 0) return orderDiff;
    return a.deckId.localeCompare(b.deckId);
  });

  return { decks, diagnostics, source: 'firestore' };
}

/**
 * Đọc cấu hình và nhật ký gần đây của Gemini AI proxy trên Firestore (chỉ đọc).
 */
export async function fetchAiProxyDashboard(
  db: Firestore | null,
  isDemo: boolean,
): Promise<AiProxyDashboardData> {
  if (isDemo || !db) {
    return buildDemoAiProxyData();
  }

  try {
    const [configSnap, logsSnap] = await Promise.all([
      getDoc(doc(db, 'aiProxy', 'config')),
      getDocs(query(collection(db, 'aiProxyLogs'), orderBy('timestamp', 'desc'), limit(25))).catch(
        () => null,
      ),
    ]);

    const configData = configSnap.exists() ? (configSnap.data() as Record<string, unknown>) : null;
    const recentLogs: AiProxyLog[] = logsSnap
      ? logsSnap.docs.map((s) => {
          const d = s.data() as Record<string, unknown>;
          const outcomeRaw = normalizeString(d.outcome)?.toLowerCase();
          const outcome: AiProxyLog['outcome'] =
            outcomeRaw === 'rate_limited'
              ? 'rate_limited'
              : outcomeRaw === 'error'
                ? 'error'
                : 'success';
          return {
            id: s.id,
            timestamp: normalizeTimestamp(d.timestamp) ?? '',
            uid: normalizeString(d.uid) ?? '—',
            task: normalizeString(d.task) ?? 'Hỏi WordNest AI',
            tokens: normalizeNumber(d.tokens, 0),
            outcome,
          };
        })
      : [];

    if (!configData && recentLogs.length === 0) {
      return {
        requestsToday: 0,
        errorRatePercent: 0,
        tokensToday: 0,
        activeAiUsers: 0,
        config: {
          model: 'gemini-3.5-flash-lite',
          dailyLimitPerUser: 30,
          enabled: false,
          status: 'not-deployed',
          updatedAt: null,
        },
        recentLogs: [],
        source: 'empty-live',
      };
    }

    const enabled = configData ? configData.enabled !== false : false;
    const errorCount = recentLogs.filter((l) => l.outcome !== 'success').length;
    const uniqueUsers = new Set(recentLogs.map((l) => l.uid).filter((u) => u && u !== '—'));

    return {
      requestsToday: normalizeNumber(configData?.requestsToday, recentLogs.length),
      errorRatePercent:
        recentLogs.length > 0 ? Math.round((errorCount / recentLogs.length) * 1000) / 10 : 0,
      tokensToday: normalizeNumber(
        configData?.tokensToday,
        recentLogs.reduce((sum, l) => sum + l.tokens, 0),
      ),
      activeAiUsers: normalizeNumber(configData?.activeAiUsers, uniqueUsers.size),
      config: {
        model: normalizeString(configData?.model) ?? 'gemini-3.5-flash-lite',
        dailyLimitPerUser: normalizeNumber(configData?.dailyLimitPerUser, 30),
        enabled,
        status: enabled ? 'active' : 'disabled',
        updatedAt: normalizeTimestamp(configData?.updatedAt),
      },
      recentLogs,
      source: 'firestore',
    };
  } catch {
    return {
      requestsToday: 0,
      errorRatePercent: 0,
      tokensToday: 0,
      activeAiUsers: 0,
      config: {
        model: 'gemini-3.5-flash-lite',
        dailyLimitPerUser: 30,
        enabled: false,
        status: 'not-deployed',
        updatedAt: null,
      },
      recentLogs: [],
      source: 'empty-live',
    };
  }
}
