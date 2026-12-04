import { describe, expect, it } from 'vitest';
import { FirebaseError } from 'firebase/app';
import { mapFirestoreErrorMessage } from './adminDataService';

describe('mapFirestoreErrorMessage', () => {
  it('returns clear actionable message for permission-denied', () => {
    const msg = mapFirestoreErrorMessage(new FirebaseError('permission-denied', 'Missing permissions'));
    expect(msg).toContain('từ chối quyền truy cập');
    expect(msg).toContain('admin: true');
    expect(msg).toContain('firestore.rules');
    expect(msg.endsWith('.')).toBe(true);
  });

  it('returns clear actionable message for failed-precondition', () => {
    const msg = mapFirestoreErrorMessage(new FirebaseError('failed-precondition', 'Index required'));
    expect(msg).toContain('chỉ mục (index)');
    expect(msg).toContain('firestore.indexes.json');
    expect(msg).toContain('thử lại');
    expect(msg.endsWith('.')).toBe(true);
  });

  it('returns clear actionable message for unavailable', () => {
    const msg = mapFirestoreErrorMessage(new FirebaseError('unavailable', 'Service unavailable'));
    expect(msg).toContain('Không thể kết nối tới Firestore');
    expect(msg).toContain('kết nối mạng');
    expect(msg).toContain('Thử lại');
    expect(msg.endsWith('.')).toBe(true);
  });

  it('handles other FirebaseError codes, generic Error, and unknown errors safely', () => {
    const other = mapFirestoreErrorMessage(new FirebaseError('deadline-exceeded', 'Timed out'));
    expect(other).toContain('deadline-exceeded');
    expect(other).toContain('Timed out');

    expect(mapFirestoreErrorMessage(new Error('Lỗi cục bộ.'))).toBe('Lỗi cục bộ.');
    expect(mapFirestoreErrorMessage(null)).toContain('không xác định');
  });
});
