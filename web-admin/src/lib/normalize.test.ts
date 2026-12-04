import { describe, expect, it } from 'vitest';
import {
  aggregateAdminData,
  isWordDueToday,
  normalizeDeckDoc,
  normalizeTimestamp,
  normalizeWordDoc,
  normalizeWordStatus,
} from './normalize';
import { parseWordsCsv } from './format';

describe('normalizeTimestamp', () => {
  it('parses ISO strings, yyyy-MM-dd dates, and Firestore Timestamp objects', () => {
    expect(normalizeTimestamp('2026-12-01T09:14:00Z')).toBe('2026-12-01T09:14:00.000Z');
    expect(normalizeTimestamp('2026-12-03')).toBe('2026-12-03');
    expect(normalizeTimestamp({ seconds: 1700000000, nanoseconds: 0 })).toBe(
      new Date(1700000000 * 1000).toISOString(),
    );
    expect(
      normalizeTimestamp({
        toDate: () => new Date('2026-11-15T18:22:00.000Z'),
      }),
    ).toBe('2026-11-15T18:22:00.000Z');
    expect(normalizeTimestamp(null)).toBeNull();
  });
});

describe('normalizeWordStatus', () => {
  it('normalizes both English storage values and Vietnamese labels', () => {
    expect(normalizeWordStatus('egg')).toBe('egg');
    expect(normalizeWordStatus('trứng')).toBe('egg');
    expect(normalizeWordStatus('CHICK')).toBe('chick');
    expect(normalizeWordStatus('chim non')).toBe('chick');
    expect(normalizeWordStatus('bird')).toBe('bird');
    expect(normalizeWordStatus('Chim bay')).toBe('bird');
    expect(normalizeWordStatus(undefined)).toBe('egg');
  });
});

describe('normalizeDeckDoc', () => {
  it('reads current and legacy deck schemas and rejects junk documents without a name', () => {
    const current = normalizeDeckDoc({
      id: 'd1',
      path: 'users/u1/decks/d1',
      data: {
        deckId: 'd1',
        userId: 'u1',
        nameDeck: 'IELTS',
        createAt: '2026-12-01T08:00:00Z',
        updatedAt: '2026-12-02T09:00:00Z',
        deleted: false,
      },
    });
    expect(current?.nameDeck).toBe('IELTS');
    expect(current?.isLegacySchema).toBe(false);
    expect(current?.deleted).toBe(false);

    const legacy = normalizeDeckDoc({
      id: 'd2',
      path: 'users/u1/decks/d2',
      data: {
        name: 'Tổ cũ',
        createdAt: { seconds: 1794766920, nanoseconds: 0 },
      },
    });
    expect(legacy?.nameDeck).toBe('Tổ cũ');
    expect(legacy?.userId).toBe('u1');
    expect(legacy?.isLegacySchema).toBe(true);
    expect(legacy?.deleted).toBe(false);

    const junk = normalizeDeckDoc({
      id: 'd-junk',
      path: 'users/u1/decks/d-junk',
      data: { deleted: false, icon: 'book' },
    });
    expect(junk).toBeNull();
  });
});

describe('normalizeWordDoc', () => {
  it('handles both flat users/{uid}/words and legacy nested users/{uid}/decks/{deckId}/words, ignoring non-user collections', () => {
    const flat = normalizeWordDoc({
      id: 'w1',
      path: 'users/u1/words/w1',
      data: {
        deckId: 'd1',
        term: 'resilient',
        meaning: 'kiên cường',
        status: 'bird',
        correctStreak: 5,
        wrongCount: 1,
        nextReviewAt: '2026-12-10',
      },
    });
    expect(flat?.userId).toBe('u1');
    expect(flat?.deckId).toBe('d1');
    expect(flat?.status).toBe('bird');

    const nested = normalizeWordDoc({
      id: 'w2',
      path: 'users/u1/decks/d-old/words/w2',
      data: {
        term: 'hatch',
        meaning: 'nở',
        status: 'trứng',
      },
    });
    expect(nested?.userId).toBe('u1');
    expect(nested?.deckId).toBe('d-old');
    expect(nested?.status).toBe('egg');

    const official = normalizeWordDoc({
      id: 'w3',
      path: 'officialDecks/ielts/words/w3',
      data: { term: 'ubiquitous', meaning: 'khắp nơi' },
    });
    expect(official).toBeNull();
  });
});

describe('aggregateAdminData', () => {
  it('discovers users without profile docs, excludes deleted items, skips junk, and computes due-today counts', () => {
    const result = aggregateAdminData({
      todayYmd: '2026-12-02',
      profiles: [
        {
          uid: 'u1',
          email: 'an@example.com',
          displayName: 'An',
          photoUrl: null,
          isActive: true,
          createdAt: '2026-11-01T00:00:00Z',
          updatedAt: '2026-12-01T00:00:00Z',
          lastLoginAt: null,
        },
      ],
      rawDecks: [
        {
          id: 'd1',
          path: 'users/u1/decks/d1',
          data: { nameDeck: 'Cơ bản', updatedAt: '2026-12-02T09:00:00Z', deleted: false },
        },
        {
          id: 'd-deleted',
          path: 'users/u1/decks/d-deleted',
          data: { nameDeck: 'Đã xóa', updatedAt: '2026-12-02T10:00:00Z', deleted: true },
        },
        {
          id: 'd-legacy',
          path: 'users/u2/decks/d-legacy',
          data: { name: 'Legacy Deck', createdAt: { seconds: 1794766920, nanoseconds: 0 } },
        },
        {
          id: 'd-junk',
          path: 'users/u2/decks/d-junk',
          data: { updatedAt: '2026-11-10T00:00:00Z' },
        },
      ],
      rawWords: [
        {
          id: 'w1',
          path: 'users/u1/words/w1',
          data: {
            deckId: 'd1',
            term: 'airport',
            meaning: 'sân bay',
            status: 'egg',
            nextReviewAt: '2026-12-02',
            deleted: false,
          },
        },
        {
          id: 'w-in-deleted-deck',
          path: 'users/u1/words/w-in-deleted-deck',
          data: {
            deckId: 'd-deleted',
            term: 'ghost',
            meaning: 'từ trong tổ đã xóa',
            status: 'chick',
            deleted: false,
          },
        },
        {
          id: 'w-soft-deleted',
          path: 'users/u1/words/w-soft-deleted',
          data: {
            deckId: 'd1',
            term: 'removed',
            meaning: 'đã xóa',
            status: 'bird',
            deleted: true,
          },
        },
        {
          id: 'w2',
          path: 'users/u2/words/w2',
          data: {
            deckId: 'd-legacy',
            term: 'beak',
            meaning: 'mỏ chim',
            status: 'chim bay',
            nextReviewAt: '2026-12-10',
          },
        },
      ],
    });

    expect(result.stats.totalUsers).toBe(2);
    expect(result.stats.totalDecks).toBe(2);
    expect(result.stats.totalWords).toBe(2);
    expect(result.stats.statusCounts).toEqual({ egg: 1, chick: 0, bird: 1 });
    expect(result.stats.skippedJunkDecks).toBe(1);

    const u1 = result.users.find((u) => u.uid === 'u1');
    const u2 = result.users.find((u) => u.uid === 'u2');

    expect(u1?.hasProfile).toBe(true);
    expect(u1?.deckCount).toBe(1);
    expect(u1?.wordCount).toBe(1);
    expect(u1?.dueTodayCount).toBe(1);
    expect(u1?.lastSyncedAt).toBe('2026-12-02T10:00:00.000Z');

    expect(u2?.hasProfile).toBe(false);
    expect(u2?.email).toBeNull();
    expect(u2?.deckCount).toBe(1);
    expect(u2?.wordCount).toBe(1);
    expect(u2?.dueTodayCount).toBe(0);
    expect(isWordDueToday(result.wordsByUser.u1[0], '2026-12-02')).toBe(true);
    expect(isWordDueToday(result.wordsByUser.u2[0], '2026-12-02')).toBe(false);
  });
});

describe('parseWordsCsv', () => {
  it('parses CSV rows with optional header and quoted values', () => {
    const csv = [
      'term,meaning,phonetic,example',
      'resilient,"kiên cường, bền bỉ",/rɪˈzɪliənt/,"Communities are resilient."',
      'broken-row-without-meaning',
      'deploy,triển khai,/dɪˈplɔɪ/,',
    ].join('\n');

    const parsed = parseWordsCsv(csv);
    expect(parsed.words).toHaveLength(2);
    expect(parsed.skippedRows).toBe(1);
    expect(parsed.words[0]).toEqual({
      term: 'resilient',
      meaning: 'kiên cường, bền bỉ',
      phonetic: '/rɪˈzɪliənt/',
      example: 'Communities are resilient.',
      note: null,
      status: 'egg',
    });
    expect(parsed.words[1].example).toBeNull();
  });
});
