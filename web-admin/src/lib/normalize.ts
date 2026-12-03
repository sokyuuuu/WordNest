import type {
  DeckRecord,
  OverviewStats,
  UserProfile,
  UserSummary,
  WordRecord,
  WordStatusKey,
} from '../types/models';

export interface RawDocumentInput {
  id: string;
  path: string;
  data: Record<string, unknown>;
}

/**
 * Chuyển mọi định dạng thời gian trên Firestore (chuỗi ISO-8601, yyyy-MM-dd, Firestore Timestamp,
 * Date hoặc epoch ms) sang chuỗi ISO-8601 (hoặc giữ nguyên yyyy-MM-dd nếu là ngày thuần).
 */
export function normalizeTimestamp(value: unknown): string | null {
  if (value == null) return null;

  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (!trimmed) return null;
    if (/^\d{4}-\d{2}-\d{2}$/.test(trimmed)) return trimmed;
    const parsed = Date.parse(trimmed);
    if (!Number.isNaN(parsed)) return new Date(parsed).toISOString();
    return trimmed;
  }

  if (value instanceof Date && !Number.isNaN(value.getTime())) {
    return value.toISOString();
  }

  if (typeof value === 'number' && Number.isFinite(value)) {
    const ms = value > 1e12 ? value : value * 1000;
    const date = new Date(ms);
    return Number.isNaN(date.getTime()) ? null : date.toISOString();
  }

  if (typeof value === 'object') {
    const maybeTs = value as {
      toDate?: () => Date;
      seconds?: number;
      nanoseconds?: number;
      _seconds?: number;
      _nanoseconds?: number;
    };
    if (typeof maybeTs.toDate === 'function') {
      const date = maybeTs.toDate();
      return Number.isNaN(date.getTime()) ? null : date.toISOString();
    }
    const seconds = typeof maybeTs.seconds === 'number' ? maybeTs.seconds : maybeTs._seconds;
    const nanos = typeof maybeTs.nanoseconds === 'number' ? maybeTs.nanoseconds : (maybeTs._nanoseconds ?? 0);
    if (typeof seconds === 'number' && Number.isFinite(seconds)) {
      const ms = seconds * 1000 + Math.floor(nanos / 1_000_000);
      return new Date(ms).toISOString();
    }
  }

  return null;
}

export function normalizeString(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function normalizeNumber(value: unknown, fallback = 0): number {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return fallback;
}

/**
 * Hỗ trợ cả giá trị chuẩn trên Android (`egg | chick | bird`) lẫn nhãn tiếng Việt
 * (`trứng | chim non | chim bay`) hoặc viết hoa cũ.
 */
export function normalizeWordStatus(raw: unknown): WordStatusKey {
  if (typeof raw !== 'string') return 'egg';
  const key = raw.trim().toLowerCase();
  if (key === 'bird' || key === 'chim bay' || key === 'chim_bay' || key === 'mastered' || key === 'learned') {
    return 'bird';
  }
  if (key === 'chick' || key === 'chim non' || key === 'chim_non' || key === 'learning') {
    return 'chick';
  }
  return 'egg';
}

/**
 * Rút trích `uid` (và `deckId` nếu lưu theo cấu trúc lồng cũ `users/{uid}/decks/{deckId}/words/{wordId}`)
 * từ đường dẫn Firestore của document. Trả về `null` nếu document không nằm trong `users/{uid}/...`.
 */
export function parseUserScopedPath(docPath: string): { uid: string; nestedDeckId: string | null } | null {
  const segments = docPath.split('/').filter(Boolean);
  if (segments.length < 4 || segments[0] !== 'users') return null;
  const uid = segments[1];
  if (!uid) return null;
  const nestedDeckId = segments[2] === 'decks' && segments.length >= 6 ? segments[3] : null;
  return { uid, nestedDeckId };
}

export function normalizeUserProfileDoc(id: string, data: Record<string, unknown>): UserProfile {
  return {
    uid: id,
    email: normalizeString(data.email),
    displayName: normalizeString(data.displayName) ?? normalizeString(data.name),
    photoUrl: normalizeString(data.photoUrl) ?? normalizeString(data.avatarUrl),
    isActive: data.is_active !== false && data.isActive !== false,
    createdAt: normalizeTimestamp(data.createAt) ?? normalizeTimestamp(data.createdAt),
    updatedAt: normalizeTimestamp(data.updatedAt),
    lastLoginAt: normalizeTimestamp(data.lastLoginAt),
  };
}

/**
 * Chuẩn hóa document Tổ (`users/{uid}/decks/{deckId}`).
 * - Đọc được cả schema mới (`nameDeck`, `createAt`, ISO string) lẫn cũ (`name`, `createdAt`, Timestamp).
 * - Bỏ qua document không có trường tên (rác).
 */
export function normalizeDeckDoc(input: RawDocumentInput): DeckRecord | null {
  const scoped = parseUserScopedPath(input.path);
  const uid = scoped?.uid ?? normalizeString(input.data.userId);
  if (!uid) return null;

  const newName = normalizeString(input.data.nameDeck);
  const legacyName = normalizeString(input.data.name);
  const nameDeck = newName ?? legacyName;
  if (!nameDeck) return null;

  const createAt = normalizeTimestamp(input.data.createAt) ?? normalizeTimestamp(input.data.createdAt);
  const updatedAt = normalizeTimestamp(input.data.updatedAt) ?? createAt;
  const isLegacySchema = Boolean(
    (!newName && legacyName) ||
      (input.data.createdAt !== undefined && input.data.createAt === undefined) ||
      (typeof input.data.updatedAt === 'object' && input.data.updatedAt !== null),
  );

  return {
    deckId: input.id,
    userId: uid,
    nameDeck,
    description: normalizeString(input.data.description),
    createAt,
    updatedAt,
    icon: normalizeString(input.data.icon) ?? 'book',
    color: normalizeString(input.data.color) ?? 'mint',
    deleted: input.data.deleted === true,
    isLegacySchema,
  };
}

/**
 * Chuẩn hóa document Từ (`users/{uid}/words/{wordId}` hoặc đường dẫn lồng cũ `users/{uid}/decks/{deckId}/words/{wordId}`).
 * - Bỏ qua document không nằm dưới `users/{uid}` hoặc thiếu trường `term` (rác).
 */
export function normalizeWordDoc(input: RawDocumentInput): WordRecord | null {
  const scoped = parseUserScopedPath(input.path);
  if (!scoped) return null;

  const term = normalizeString(input.data.term) ?? normalizeString(input.data.word);
  if (!term) return null;

  const meaning = normalizeString(input.data.meaning) ?? '';
  const deckId = normalizeString(input.data.deckId) ?? scoped.nestedDeckId ?? '';
  const createAt = normalizeTimestamp(input.data.createAt) ?? normalizeTimestamp(input.data.createdAt);
  const updatedAt = normalizeTimestamp(input.data.updatedAt) ?? createAt;

  return {
    wordId: input.id,
    userId: scoped.uid,
    deckId,
    term,
    meaning,
    phonetic: normalizeString(input.data.phonetic),
    example: normalizeString(input.data.example),
    note: normalizeString(input.data.note),
    status: normalizeWordStatus(input.data.status),
    correctStreak: Math.max(0, Math.trunc(normalizeNumber(input.data.correctStreak, 0))),
    wrongCount: Math.max(0, Math.trunc(normalizeNumber(input.data.wrongCount, 0))),
    intervalDays: Math.max(0, Math.trunc(normalizeNumber(input.data.intervalDays, 0))),
    nextReviewAt: normalizeTimestamp(input.data.nextReviewAt),
    lastReviewedAt: normalizeTimestamp(input.data.lastReviewedAt),
    createAt,
    updatedAt,
    deleted: input.data.deleted === true,
  };
}

/** Lấy ngày hôm nay theo giờ địa phương dạng `YYYY-MM-DD` (khớp với `DateTimeUtil.todayDate()` trên Android). */
export function getLocalTodayYmd(now: Date = new Date()): string {
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, '0');
  const d = String(now.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

/**
 * Khớp `WordDao.observeDueCountByUser`: từ chưa xóa, thuộc Tổ chưa xóa, có `nextReviewAt <= today`.
 */
export function isWordDueToday(word: WordRecord, todayYmd: string = getLocalTodayYmd()): boolean {
  if (word.deleted || !word.nextReviewAt) return false;
  const datePart = word.nextReviewAt.slice(0, 10);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(datePart)) return false;
  return datePart <= todayYmd;
}

export function pickLatestIso(a: string | null, b: string | null): string | null {
  if (!a) return b;
  if (!b) return a;
  const ta = Date.parse(a);
  const tb = Date.parse(b);
  if (!Number.isNaN(ta) && !Number.isNaN(tb)) {
    return tb > ta ? b : a;
  }
  return b > a ? b : a;
}

export interface AggregationInput {
  profiles: UserProfile[];
  rawDecks: RawDocumentInput[];
  rawWords: RawDocumentInput[];
  todayYmd?: string;
}

export interface AggregatedAdminData {
  stats: OverviewStats;
  users: UserSummary[];
  decksByUser: Record<string, DeckRecord[]>;
  wordsByUser: Record<string, WordRecord[]>;
}

export function aggregateAdminData(input: AggregationInput): AggregatedAdminData {
  const todayYmd = input.todayYmd ?? getLocalTodayYmd();

  const profileMap = new Map<string, UserProfile>();
  const allUids = new Set<string>();

  for (const profile of input.profiles) {
    profileMap.set(profile.uid, profile);
    allUids.add(profile.uid);
  }

  let skippedJunkDecks = 0;
  let skippedJunkWords = 0;

  const allDecksByUser = new Map<string, DeckRecord[]>();
  const deletedDeckIdsByUser = new Map<string, Set<string>>();
  const lastSyncedByUser = new Map<string, string | null>();

  const bumpSync = (uid: string, ts: string | null) => {
    if (!ts) return;
    lastSyncedByUser.set(uid, pickLatestIso(lastSyncedByUser.get(uid) ?? null, ts));
  };

  for (const profile of input.profiles) {
    bumpSync(profile.uid, profile.updatedAt ?? profile.lastLoginAt ?? profile.createdAt);
  }

  for (const rawDeck of input.rawDecks) {
    const deck = normalizeDeckDoc(rawDeck);
    if (!deck) {
      skippedJunkDecks++;
      continue;
    }
    allUids.add(deck.userId);
    bumpSync(deck.userId, deck.updatedAt ?? deck.createAt);
    if (deck.deleted) {
      let set = deletedDeckIdsByUser.get(deck.userId);
      if (!set) {
        set = new Set<string>();
        deletedDeckIdsByUser.set(deck.userId, set);
      }
      set.add(deck.deckId);
    } else {
      const list = allDecksByUser.get(deck.userId) ?? [];
      list.push(deck);
      allDecksByUser.set(deck.userId, list);
    }
  }

  const activeWordsByUser = new Map<string, WordRecord[]>();

  for (const rawWord of input.rawWords) {
    // Chỉ tính document nằm dưới users/{uid}/...
    if (!parseUserScopedPath(rawWord.path)) continue;
    const word = normalizeWordDoc(rawWord);
    if (!word) {
      skippedJunkWords++;
      continue;
    }
    allUids.add(word.userId);
    bumpSync(word.userId, word.updatedAt ?? word.createAt);
    const userDeletedDecks = deletedDeckIdsByUser.get(word.userId);
    if (word.deleted || (word.deckId && userDeletedDecks?.has(word.deckId))) {
      continue;
    }
    const list = activeWordsByUser.get(word.userId) ?? [];
    list.push(word);
    activeWordsByUser.set(word.userId, list);
  }

  const decksByUser: Record<string, DeckRecord[]> = {};
  const wordsByUser: Record<string, WordRecord[]> = {};
  const users: UserSummary[] = [];

  const statusCounts: Record<WordStatusKey, number> = { egg: 0, chick: 0, bird: 0 };
  let totalDecks = 0;
  let totalWords = 0;

  for (const uid of allUids) {
    const profile = profileMap.get(uid) ?? null;
    const decks = (allDecksByUser.get(uid) ?? []).sort((a, b) =>
      (b.updatedAt ?? b.createAt ?? '').localeCompare(a.updatedAt ?? a.createAt ?? ''),
    );
    const words = (activeWordsByUser.get(uid) ?? []).sort((a, b) =>
      (b.updatedAt ?? b.createAt ?? '').localeCompare(a.updatedAt ?? a.createAt ?? ''),
    );

    decksByUser[uid] = decks;
    wordsByUser[uid] = words;

    let eggCount = 0;
    let chickCount = 0;
    let birdCount = 0;
    let dueTodayCount = 0;

    for (const w of words) {
      if (w.status === 'egg') eggCount++;
      else if (w.status === 'chick') chickCount++;
      else birdCount++;
      if (isWordDueToday(w, todayYmd)) dueTodayCount++;
    }

    totalDecks += decks.length;
    totalWords += words.length;
    statusCounts.egg += eggCount;
    statusCounts.chick += chickCount;
    statusCounts.bird += birdCount;

    users.push({
      uid,
      email: profile?.email ?? null,
      displayName: profile?.displayName ?? null,
      hasProfile: Boolean(profile && (profile.email || profile.displayName)),
      deckCount: decks.length,
      wordCount: words.length,
      dueTodayCount,
      eggCount,
      chickCount,
      birdCount,
      lastSyncedAt: lastSyncedByUser.get(uid) ?? null,
    });
  }

  users.sort((a, b) => {
    const ta = a.lastSyncedAt ? Date.parse(a.lastSyncedAt) : -1;
    const tb = b.lastSyncedAt ? Date.parse(b.lastSyncedAt) : -1;
    if (tb !== ta) return tb - ta;
    return a.uid.localeCompare(b.uid);
  });

  return {
    stats: {
      totalUsers: users.length,
      totalDecks,
      totalWords,
      statusCounts,
      skippedJunkDecks,
      skippedJunkWords,
    },
    users,
    decksByUser,
    wordsByUser,
  };
}
