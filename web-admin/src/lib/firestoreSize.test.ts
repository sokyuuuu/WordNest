import { describe, expect, it } from 'vitest';
import {
  FIRESTORE_PREFLIGHT_MAX_BYTES,
  checkOfficialDeckPreflightSize,
  estimateOfficialDeckDocumentBytes,
  utf8ByteLength,
} from './firestoreSize';

describe('firestoreSize estimator', () => {
  it('computes UTF-8 byte length accurately for Vietnamese diacritics and emoji', () => {
    expect(utf8ByteLength('abc')).toBe(3);
    expect(utf8ByteLength('Từ vựng tiếng Việt')).toBeGreaterThan('Từ vựng tiếng Việt'.length);
    expect(utf8ByteLength('🪺')).toBe(4);
  });

  it('includes document name, field names, Timestamp, and overhead', () => {
    const small = estimateOfficialDeckDocumentBytes('deck-basic', {
      name: 'Cơ bản',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      visible: true,
      order: 1,
      wordCount: 0,
      words: [],
      createdAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      createdBy: 'admin-uid-1',
      updatedBy: 'admin-uid-1',
    });
    expect(small).toBeGreaterThan(180);
    expect(small).toBeLessThan(1024);
  });

  it('rejects 500 heavy Unicode words that exceed the 512 KiB preflight threshold', () => {
    // 500 từ đều hợp lệ về số lượng nhưng mỗi từ mang tiếng Việt giàu byte (UTF-8 multi-byte)
    const heavyMeaning = 'Nghĩa tiếng Việt rất dài có dấu để kiểm thử giới hạn dung lượng. '.repeat(6).trim();
    const heavyExample = 'Câu ví dụ minh họa ngữ cảnh sử dụng thực tế trong giao tiếp hằng ngày. '.repeat(5).trim();
    const heavyNote = 'Ghi chú ngữ pháp và cách phát âm chi tiết cho người học tiếng Anh. '.repeat(5).trim();

    const words = Array.from({ length: 500 }, (_, i) => ({
      term: `unicode-term-${i}`,
      meaning: heavyMeaning,
      phonetic: `/ˈfəʊ.net.ɪk.${i}/`,
      example: heavyExample,
      note: heavyNote,
      status: 'egg',
    }));

    const payload = {
      name: 'Tổ 500 từ Unicode nặng',
      description: 'Kiểm thử 500 từ không đồng nghĩa dưới 512 KiB',
      category: 'IELTS',
      icon: 'globe',
      color: 'yellow',
      version: 'v1',
      visible: true,
      order: 1,
      wordCount: words.length,
      words,
      createdAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      createdBy: 'admin-uid',
      updatedBy: 'admin-uid',
    };

    const result = checkOfficialDeckPreflightSize('deck-heavy-unicode', payload);
    expect(result.limitBytes).toBe(FIRESTORE_PREFLIGHT_MAX_BYTES);
    expect(result.estimatedBytes).toBeGreaterThan(FIRESTORE_PREFLIGHT_MAX_BYTES);
    expect(result.ok).toBe(false);
  });

  it('accepts normal 500 concise words well below 512 KiB', () => {
    const words = Array.from({ length: 500 }, (_, i) => ({
      term: `word-${i}`,
      meaning: `nghĩa ${i}`,
      phonetic: null,
      example: null,
      note: null,
      status: 'egg',
    }));

    const result = checkOfficialDeckPreflightSize('deck-500-light', {
      name: 'Tổ 500 từ gọn',
      description: '',
      category: 'Cơ bản',
      icon: 'book',
      color: 'mint',
      version: 'v1',
      visible: false,
      order: 1,
      wordCount: words.length,
      words,
      createdAt: { seconds: 1700000000, nanoseconds: 0 },
      updatedAt: { seconds: 1700000000, nanoseconds: 0 },
      createdBy: 'admin-uid',
      updatedBy: 'admin-uid',
    });

    expect(result.ok).toBe(true);
    expect(result.estimatedBytes).toBeLessThan(FIRESTORE_PREFLIGHT_MAX_BYTES);
  });
});
