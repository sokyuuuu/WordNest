import { describe, expect, it } from 'vitest';
import {
  OFFICIAL_DECK_LIMITS,
  normalizeTermKey,
  parseOfficialDeckDoc,
  validateOfficialDeckForWrite,
  validateOfficialDeckMetadata,
  validateOfficialDeckWords,
} from './officialDeckValidation';
import { APP_SEED_OFFICIAL_DECKS } from './demoData';

describe('officialDeckValidation', () => {
  it('validates metadata bounds and enums using Unicode code points without truncating', () => {
    const ok = validateOfficialDeckMetadata({
      name: '  Từ vựng cơ bản  ',
      description: '  Mô tả ngắn  ',
      category: 'Cơ bản',
      icon: 'book',
      color: 'yellow',
      version: 'v1',
      order: 1,
      visible: false,
    });
    expect(ok.ok).toBe(true);
    expect(ok.value?.name).toBe('Từ vựng cơ bản');

    const tooLongName = validateOfficialDeckMetadata({
      name: 'ă'.repeat(OFFICIAL_DECK_LIMITS.maxNameLength + 1),
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      order: 0,
      visible: false,
    });
    expect(tooLongName.ok).toBe(false);
    expect(tooLongName.fieldErrors.name).toContain('tối đa 100 ký tự');

    const badEnums = validateOfficialDeckMetadata(
      {
        name: 'Valid',
        description: '',
        category: 'Unknown' as never,
        icon: 'rocket' as never,
        color: 'neon' as never,
        version: '',
        order: -1,
        visible: undefined,
      },
      { requireVisible: true },
    );
    expect(badEnums.ok).toBe(false);
    expect(badEnums.fieldErrors.category).toBeDefined();
    expect(badEnums.fieldErrors.icon).toBeDefined();
    expect(badEnums.fieldErrors.color).toBeDefined();
    expect(badEnums.fieldErrors.version).toBeDefined();
    expect(badEnums.fieldErrors.order).toBeDefined();
    expect(badEnums.fieldErrors.visible).toBeDefined();
  });

  it('catches invalid words at beginning, middle, and end of array and rejects unknown status', () => {
    const makeWord = (i: number) => ({
      term: `term-${i}`,
      meaning: `nghĩa ${i}`,
      phonetic: null,
      example: null,
      note: null,
      status: 'egg' as const,
    });

    // Lỗi ở đầu mảng
    const badFirst = [makeWord(0), makeWord(1), makeWord(2)];
    badFirst[0] = { ...badFirst[0], term: '   ' };
    expect(validateOfficialDeckWords(badFirst).ok).toBe(false);

    // Lỗi ở giữa mảng (status lạ không bị âm thầm biến thành egg)
    const badMiddle: unknown[] = [makeWord(0), { ...makeWord(1), status: 'BIRD' }, makeWord(2)];
    const midRes = validateOfficialDeckWords(badMiddle);
    expect(midRes.ok).toBe(false);
    expect(midRes.issues[0].index).toBe(1);
    expect(midRes.issues[0].field).toBe('status');

    // Lỗi ở cuối mảng (nghĩa rỗng)
    const badEnd = [makeWord(0), makeWord(1), { ...makeWord(2), meaning: '' }];
    const endRes = validateOfficialDeckWords(badEnd);
    expect(endRes.ok).toBe(false);
    expect(endRes.issues[0].index).toBe(2);
    expect(endRes.issues[0].field).toBe('meaning');
  });

  it('detects duplicate terms via NFC lowercase key without mutating trimmed term', () => {
    const composed = 'caf\u00E9';
    const decomposed = 'cafe\u0301';
    expect(normalizeTermKey(`  ${composed} `)).toBe(normalizeTermKey(decomposed.toUpperCase()));

    const res = validateOfficialDeckWords([
      { term: composed, meaning: 'quán cà phê', phonetic: null, example: null, note: null, status: 'egg' },
      { term: decomposed, meaning: 'cà phê', phonetic: null, example: null, note: null, status: 'chick' },
    ]);
    expect(res.ok).toBe(false);
    expect(res.duplicateKeys).toHaveLength(1);
  });

  it('rejects arrays with more than 500 words', () => {
    const words = Array.from({ length: 501 }, (_, i) => ({
      term: `word-${i}`,
      meaning: `nghĩa ${i}`,
      phonetic: null,
      example: null,
      note: null,
      status: 'egg' as const,
    }));
    const res = validateOfficialDeckWords(words);
    expect(res.ok).toBe(false);
    expect(res.issues.some((i) => i.message.includes('500'))).toBe(true);
  });

  it('fails closed when visible is missing on Firestore doc and flags non-repairable corrupt createdAt', () => {
    const missingVisible = parseOfficialDeckDoc('legacy-1', {
      name: 'Tổ cũ thiếu visible',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      order: 1,
      wordCount: 0,
      words: [],
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedBy: 'admin-1',
    });
    expect(missingVisible.deck?.visible).toBe(false);
    expect(missingVisible.diagnostic?.reasons.some((r) => r.includes('visible'))).toBe(true);
    expect(missingVisible.diagnostic?.canRepair).toBe(true);

    const badCreatedAt = parseOfficialDeckDoc('corrupt-1', {
      name: 'Tổ hỏng createdAt',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      visible: false,
      order: 1,
      wordCount: 0,
      words: [],
      createdAt: 'not-a-timestamp',
      createdBy: 'admin-1',
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedBy: 'admin-1',
    });
    expect(badCreatedAt.diagnostic?.canRepair).toBe(false);
  });

  it('validates all 5 APP_SEED_OFFICIAL_DECKS fixtures cleanly (T031)', () => {
    expect(APP_SEED_OFFICIAL_DECKS).toHaveLength(5);
    const expectedIds = ['deck-basic', 'deck-travel', 'deck-ielts', 'deck-it', 'deck-birds'];
    expect(APP_SEED_OFFICIAL_DECKS.map((d) => d.deckId)).toEqual(expectedIds);

    APP_SEED_OFFICIAL_DECKS.forEach((deck, index) => {
      const check = validateOfficialDeckForWrite({
        deckId: deck.deckId,
        metadata: {
          name: deck.name,
          description: deck.description,
          category: deck.category,
          icon: deck.icon as never,
          color: deck.color as never,
          version: deck.version,
          order: index + 1,
          visible: true,
        },
        words: deck.words,
        uid: 'seed-admin-uid',
        requireVisible: true,
      });
      expect(check.ok, `Seed deck ${deck.deckId} failed: ${check.message}`).toBe(true);
      expect(check.words?.length).toBe(deck.wordCount);
    });
  });
});
