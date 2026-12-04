import { describe, expect, it } from 'vitest';
import {
  DECK_ICON_META,
  MAX_CSV_FILE_BYTES,
  deckIconEmoji,
  deckIconLabel,
  normalizeDeckIconKey,
  parseWordsCsv,
  type CanonicalDeckIcon,
} from './format';

describe('deckIconLabel / deckIconEmoji / normalizeDeckIconKey', () => {
  const canonicalKeys: CanonicalDeckIcon[] = [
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
  ];

  it('supports all 10 canonical Android DeckStyle icons', () => {
    for (const key of canonicalKeys) {
      expect(normalizeDeckIconKey(key)).toBe(key);
      expect(deckIconEmoji(key)).toBe(DECK_ICON_META[key].emoji);
      expect(deckIconLabel(key)).toBe(DECK_ICON_META[key].label);
    }
  });

  it('maps English aliases and legacy Vietnamese icon values safely', () => {
    expect(normalizeDeckIconKey('sách')).toBe('book');
    expect(deckIconEmoji('sách')).toBe('📚');
    expect(deckIconLabel('sách')).toBe('Sách');

    expect(normalizeDeckIconKey('máy bay')).toBe('plane');
    expect(deckIconEmoji('máy bay')).toBe('✈️');
    expect(deckIconLabel('máy bay')).toBe('Du lịch');
    expect(deckIconLabel('flight')).toBe('Du lịch');

    expect(normalizeDeckIconKey('  Địa cầu  ')).toBe('globe');
    expect(deckIconLabel('language')).toBe('Thế giới');

    expect(deckIconLabel('bóng đèn')).toBe('Ý tưởng');
    expect(deckIconLabel('công việc')).toBe('Công việc');
    expect(deckIconLabel('work')).toBe('Công việc');
    expect(deckIconLabel('trường học')).toBe('Học tập');
    expect(deckIconLabel('lập trình')).toBe('Lập trình');
    expect(deckIconLabel('âm nhạc')).toBe('Âm nhạc');
    expect(deckIconLabel('trái tim')).toBe('Yêu thích');
    expect(deckIconLabel('ngôi sao')).toBe('Nổi bật');
  });

  it('falls back safely without crashing on unknown or empty icon values', () => {
    for (const raw of ['', '   ', null, undefined, 'biểu tượng lạ', 'rocket']) {
      expect(normalizeDeckIconKey(raw)).toBeNull();
      expect(deckIconEmoji(raw)).toBe('🪺');
      expect(deckIconLabel(raw)).toBe('Mặc định');
    }
  });
});

describe('parseWordsCsv record-based parser (T043, T045)', () => {
  it('handles UTF-8 BOM, CRLF, quoted commas, escaped quotes, and multiline quoted cells', () => {
    const csv =
      '\uFEFFterm,meaning,phonetic,example\r\n' +
      'resilient,"kiên cường, bền bỉ",/rɪˈzɪliənt/,"She said ""Stay strong.""\r\nAnd kept going."\r\n' +
      'orbit,quỹ đạo,,The moon is in orbit.\r\n';

    const res = parseWordsCsv(csv);
    expect(res.structuralError).toBeNull();
    expect(res.rowErrors).toEqual([]);
    expect(res.words).toHaveLength(2);
    expect(res.words[0]).toEqual({
      term: 'resilient',
      meaning: 'kiên cường, bền bỉ',
      phonetic: '/rɪˈzɪliənt/',
      example: 'She said "Stay strong."\nAnd kept going.',
      note: null,
      status: 'egg',
    });
    expect(res.words[1]).toEqual({
      term: 'orbit',
      meaning: 'quỹ đạo',
      phonetic: null,
      example: 'The moon is in orbit.',
      note: null,
      status: 'egg',
    });
  });

  it('rejects entire file on unclosed quote, extra columns (>4), or file exceeding 2 MiB', () => {
    const unclosed = 'term,meaning\nplanet,"hành tinh chưa đóng ngoặc';
    const r1 = parseWordsCsv(unclosed);
    expect(r1.structuralError).toContain('ngoặc kép');
    expect(r1.words).toEqual([]);

    const extraCols = 'term,meaning,phonetic,example,status\nplanet,hành tinh,,ex,bird';
    const r2 = parseWordsCsv(extraCols);
    expect(r2.structuralError).toContain('tối đa 4 cột');
    expect(r2.words).toEqual([]);

    const tooBig = parseWordsCsv('planet,hành tinh', MAX_CSV_FILE_BYTES + 1);
    expect(tooBig.structuralError).toContain('2 MiB');
  });

  it('reports line numbers and reasons for missing meaning, bounds overflow, and duplicate terms without truncating', () => {
    const csv = [
      'term,meaning,phonetic,example',
      'planet,hành tinh,,Earth is a planet.',
      'broken-no-meaning,',
      'PLANET,trùng lặp hoa thường,,',
      `${'x'.repeat(101)},quá 100 ký tự,,`,
      'orbit,quỹ đạo,,',
    ].join('\n');

    const res = parseWordsCsv(csv);
    expect(res.structuralError).toBeNull();
    expect(res.words.map((w) => w.term)).toEqual(['planet', 'orbit']);
    expect(res.rowErrors).toHaveLength(3);
    expect(res.rowErrors[0]).toMatchObject({ line: 3 });
    expect(res.rowErrors[0].reason).toContain('nghĩa');
    expect(res.rowErrors[1]).toMatchObject({ line: 4 });
    expect(res.rowErrors[1].reason).toContain('Trùng từ');
    expect(res.rowErrors[2]).toMatchObject({ line: 5 });
    expect(res.rowErrors[2].reason).toContain('100 ký tự');
  });
});
