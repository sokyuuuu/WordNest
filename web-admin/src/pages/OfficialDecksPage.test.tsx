import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { OfficialDeck, OfficialDecksListData, ServiceResult } from '../types/models';

const mockUseAuth = vi.fn();
const mockGetFirebaseServices = vi.fn();
const mockListOfficialDecks = vi.fn();
const mockSeedOfficialDecks = vi.fn();
const mockCreateOfficialDeck = vi.fn();
const mockUpdateOfficialDeckMetadata = vi.fn();
const mockSetOfficialDeckVisible = vi.fn();
const mockDeleteOfficialDeck = vi.fn();
const mockReplaceOfficialDeckWords = vi.fn();

vi.mock('../context/AuthContext', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../lib/firebase', () => ({
  getFirebaseServices: () => mockGetFirebaseServices(),
}));

vi.mock('../services/officialDecksService', async () => {
  const actual = await vi.importActual<typeof import('../services/officialDecksService')>(
    '../services/officialDecksService',
  );
  return {
    ...actual,
    listOfficialDecks: (...args: unknown[]) => mockListOfficialDecks(...args),
    seedOfficialDecks: (...args: unknown[]) => mockSeedOfficialDecks(...args),
    createOfficialDeck: (...args: unknown[]) => mockCreateOfficialDeck(...args),
    updateOfficialDeckMetadata: (...args: unknown[]) => mockUpdateOfficialDeckMetadata(...args),
    setOfficialDeckVisible: (...args: unknown[]) => mockSetOfficialDeckVisible(...args),
    deleteOfficialDeck: (...args: unknown[]) => mockDeleteOfficialDeck(...args),
    replaceOfficialDeckWords: (...args: unknown[]) => mockReplaceOfficialDeckWords(...args),
  };
});

import { OfficialDecksPage } from './OfficialDecksPage';

const LIVE_ADMIN_SESSION = {
  uid: 'admin-uid-1',
  email: 'admin@wordnest.app',
  displayName: 'Admin',
  isDemo: false,
};

const DEMO_ADMIN_SESSION = {
  uid: 'demo-admin-uid',
  email: 'admin@wordnest.app',
  displayName: 'Quản trị viên (Xem thử)',
  isDemo: true,
};

const SAMPLE_DECK: OfficialDeck = {
  deckId: 'deck-basic',
  name: 'Giao tiếp cơ bản',
  description: 'Từ vựng hằng ngày',
  category: 'Cơ bản',
  wordCount: 2,
  version: 'v1',
  visible: true,
  order: 1,
  icon: 'book',
  color: 'mint',
  createdAt: '2026-04-10T00:00:00.000Z',
  updatedAt: '2026-04-12T00:00:00.000Z',
  createdBy: 'admin-uid-1',
  updatedBy: 'admin-uid-1',
  updatedAtRevision: { seconds: 1700000100, nanoseconds: 0 },
  source: 'firestore',
  words: [
    {
      term: 'hello',
      meaning: 'xin chào',
      phonetic: '/həˈloʊ/',
      example: 'Hello everyone!',
      note: null,
      status: 'egg',
    },
    {
      term: 'thanks',
      meaning: 'cảm ơn',
      phonetic: '/θæŋks/',
      example: 'Thanks a lot.',
      note: null,
      status: 'chick',
    },
  ],
};

function okList(decks: OfficialDeck[], source: 'firestore' | 'app-seed-preview' = 'firestore'): ServiceResult<OfficialDecksListData> {
  return {
    ok: true,
    data: {
      decks,
      diagnostics: [],
      source,
    },
  };
}

describe('OfficialDecksPage (T026, T034, T040, T049)', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    mockGetFirebaseServices.mockReturnValue({ db: { __mockDb: true } });
    mockUseAuth.mockReturnValue({
      session: LIVE_ADMIN_SESSION,
      isDemoMode: false,
      authReady: true,
      loading: false,
    });
  });

  // ── T026: Load error + Retry + stale async guard ──────────────────────────
  it('clears loading in finally on rejected load and recovers on Retry (T026)', async () => {
    mockListOfficialDecks
      .mockRejectedValueOnce(new Error('Mất kết nối tạm thời'))
      .mockResolvedValueOnce(okList([SAMPLE_DECK]));

    render(<OfficialDecksPage />);

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('Mất kết nối tạm thời');

    const retryBtn = within(alert).getByRole('button', { name: /Thử lại/i });
    fireEvent.click(retryBtn);

    await waitFor(() => {
      expect(screen.getByText('Giao tiếp cơ bản')).toBeInTheDocument();
    });
    expect(mockListOfficialDecks).toHaveBeenCalledTimes(2);
  });

  it('ignores stale async load response after unmount or logout (T026)', async () => {
    let resolvePending!: (val: ServiceResult<OfficialDecksListData>) => void;
    mockListOfficialDecks.mockImplementationOnce(
      () =>
        new Promise<ServiceResult<OfficialDecksListData>>((resolve) => {
          resolvePending = resolve;
        }),
    );

    const { rerender, unmount } = render(<OfficialDecksPage />);

    // Giả lập đăng xuất giữa lúc đang tải
    mockUseAuth.mockReturnValue({
      session: null,
      isDemoMode: false,
      authReady: true,
      loading: false,
    });
    rerender(<OfficialDecksPage />);

    await act(async () => {
      resolvePending(okList([SAMPLE_DECK]));
      await Promise.resolve();
    });

    // Dữ liệu của request cũ không được đổ vào UI sau khi đã đăng xuất
    expect(screen.queryByText('Giao tiếp cơ bản')).not.toBeInTheDocument();
    unmount();
  });

  // ── T034: Demo mode & Seed UI ─────────────────────────────────────────────
  it('locks all write actions in Demo mode and never triggers Firestore mutations (T034)', async () => {
    mockUseAuth.mockReturnValue({
      session: DEMO_ADMIN_SESSION,
      isDemoMode: true,
      authReady: true,
      loading: false,
    });
    mockListOfficialDecks.mockResolvedValueOnce(okList([SAMPLE_DECK], 'app-seed-preview'));

    render(<OfficialDecksPage />);

    await screen.findByText('Giao tiếp cơ bản');
    expect(screen.getByText(/Chế độ Xem thử \(chỉ đọc\)/i)).toBeInTheDocument();

    const seedBtn = screen.getByRole('button', { name: /Khởi tạo 5 Tổ mẫu/i });
    const addBtn = screen.getByRole('button', { name: /Thêm Tổ/i });
    const saveMetaBtn = screen.getByRole('button', { name: /Lưu thông tin Tổ/i });
    const deleteBtn = screen.getByRole('button', { name: /Xóa Tổ/i });
    const visibleCheckbox = screen.getByLabelText(/Hiển thị Tổ Giao tiếp cơ bản/i);

    expect(seedBtn).toBeDisabled();
    expect(addBtn).toBeDisabled();
    expect(saveMetaBtn).toBeDisabled();
    expect(deleteBtn).toBeDisabled();
    expect(visibleCheckbox).toBeDisabled();

    fireEvent.click(seedBtn);
    expect(mockSeedOfficialDecks).not.toHaveBeenCalled();
  });

  it('prevents double-click duplicate seed, displays created/skipped counts, and surfaces permission errors (T034)', async () => {
    mockListOfficialDecks
      .mockResolvedValueOnce(okList([]))
      .mockResolvedValueOnce(okList([SAMPLE_DECK]));

    let resolveSeed!: (val: ServiceResult<{ created: number; skipped: number; createdIds: string[]; skippedIds: string[] }>) => void;
    mockSeedOfficialDecks.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveSeed = resolve;
        }),
    );

    render(<OfficialDecksPage />);

    await screen.findByText(/Kho Tổ chính thức trên Firestore đang trống/i);
    const topSeedButtons = screen.getAllByRole('button', { name: /Khởi tạo 5 Tổ mẫu/i });

    // Bấm liên tiếp 2 lần trước khi promise xong
    fireEvent.click(topSeedButtons[0]);
    fireEvent.click(topSeedButtons[0]);
    expect(mockSeedOfficialDecks).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveSeed({
        ok: true,
        data: {
          created: 4,
          skipped: 1,
          createdIds: ['deck-travel', 'deck-ielts', 'deck-it', 'deck-birds'],
          skippedIds: ['deck-basic'],
        },
      });
      await Promise.resolve();
    });

    await waitFor(() => {
      expect(screen.getByText(/tạo mới 4 Tổ, bỏ qua 1 Tổ đã tồn tại/i)).toBeInTheDocument();
    });
    expect(mockListOfficialDecks).toHaveBeenCalledTimes(2);

    // Lần thử thứ 2 bị từ chối quyền
    mockSeedOfficialDecks.mockResolvedValueOnce({
      ok: false,
      error: {
        code: 'permission-denied',
        message: 'Firestore từ chối quyền thao tác Kho Tổ chính thức.',
        retryable: false,
      },
    });
    fireEvent.click(screen.getByRole('button', { name: /Khởi tạo 5 Tổ mẫu/i }));
    await waitFor(() => {
      expect(screen.getByRole('alert').textContent).toContain('Firestore từ chối quyền');
    });
  });

  // ── T040: CRUD valid, invalid, cancel delete, revision conflict ───────────
  it('validates metadata, supports creating draft, cancel vs confirm delete, and preserves draft on conflict (T040)', async () => {
    mockListOfficialDecks
      .mockResolvedValueOnce(okList([SAMPLE_DECK]))
      .mockResolvedValueOnce(okList([SAMPLE_DECK]))
      .mockResolvedValueOnce(okList([]));

    mockCreateOfficialDeck.mockResolvedValueOnce({
      ok: true,
      data: { deckId: 'uuid-new-1' },
    });

    render(<OfficialDecksPage />);
    await screen.findByText('Giao tiếp cơ bản');

    // 1. Tạo Tổ mới: để trống tên -> chặn inline, không gọi service
    fireEvent.click(screen.getByRole('button', { name: /^Thêm Tổ$/i }));
    fireEvent.click(screen.getByRole('button', { name: /Tạo Tổ mới/i }));
    expect(await screen.findByText(/Chưa nhập tên Tổ/i)).toBeInTheDocument();
    expect(mockCreateOfficialDeck).not.toHaveBeenCalled();

    // Nhập tên hợp lệ -> tạo Tổ nháp (visible mặc định false)
    fireEvent.change(screen.getByLabelText(/Tên Tổ/i), { target: { value: 'TOEIC Văn phòng' } });
    fireEvent.click(screen.getByRole('button', { name: /Tạo Tổ mới/i }));
    await waitFor(() => {
      expect(mockCreateOfficialDeck).toHaveBeenCalledWith(
        expect.objectContaining({ uid: 'admin-uid-1' }),
        expect.objectContaining({ name: 'TOEIC Văn phòng', visible: false }),
      );
      expect(screen.getByText(/Đã tạo Tổ mới “TOEIC Văn phòng”/i)).toBeInTheDocument();
    });
    // Chờ loadDecks sau commit xong hẳn và form quay lại chế độ chỉnh sửa
    await screen.findByRole('button', { name: /Lưu thông tin Tổ/i });

    // 2. Xung đột revision khi sửa metadata -> giữ nguyên bản nháp đã gõ và hiện nút tải lại
    mockUpdateOfficialDeckMetadata.mockResolvedValueOnce({
      ok: false,
      error: {
        code: 'conflict',
        message: 'Dữ liệu Tổ đã được chỉnh sửa từ phiên admin khác.',
        retryable: false,
      },
    });

    const nameInput = screen.getByLabelText(/Tên Tổ/i) as HTMLInputElement;
    fireEvent.change(nameInput, { target: { value: 'Tên nháp chưa lưu' } });
    fireEvent.click(screen.getByRole('button', { name: /Lưu thông tin Tổ/i }));

    await waitFor(() => {
      expect(
        screen.getByText(/Tổ đã được cập nhật từ phiên quản trị khác/i),
      ).toBeInTheDocument();
    });
    // Bản nháp vẫn nguyên vẹn trong input
    expect((screen.getByLabelText(/Tên Tổ/i) as HTMLInputElement).value).toBe('Tên nháp chưa lưu');

    // 3. Xóa Tổ: bấm Hủy trong modal -> không gọi deleteOfficialDeck
    fireEvent.click(screen.getByRole('button', { name: /Xóa Tổ/i }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: /^Hủy$/i }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mockDeleteOfficialDeck).not.toHaveBeenCalled();

    // Xác nhận xóa -> gọi deleteOfficialDeck với revision
    mockDeleteOfficialDeck.mockResolvedValueOnce({ ok: true, data: undefined });
    fireEvent.click(screen.getByRole('button', { name: /Xóa Tổ/i }));
    const dialog2 = await screen.findByRole('dialog');
    fireEvent.click(within(dialog2).getByRole('button', { name: /Xác nhận xóa/i }));

    await waitFor(() => {
      expect(mockDeleteOfficialDeck).toHaveBeenCalledWith(
        expect.objectContaining({ uid: 'admin-uid-1' }),
        'deck-basic',
        SAMPLE_DECK.updatedAtRevision,
      );
    });
  });

  // ── T049: CSV preview, cancel, append/replace, double-click, quota error ──
  it('previews CSV without auto-writing, supports cancel, append/replace, double-click guard, and preserves draft on quota error (T049)', async () => {
    mockListOfficialDecks
      .mockResolvedValueOnce(okList([SAMPLE_DECK]))
      .mockResolvedValueOnce(okList([SAMPLE_DECK]));

    render(<OfficialDecksPage />);
    await screen.findByText('Giao tiếp cơ bản');

    const fileInput = screen.getByLabelText(/Chọn tệp CSV để nhập từ/i) as HTMLInputElement;
    const csvContent = [
      'term,meaning,phonetic,example',
      'resilient,"kiên cường, bền bỉ",/rɪˈzɪliənt/,"Communities are resilient."',
      'broken-no-meaning',
      'agile,linh hoạt,/ˈædʒaɪl/,"Agile teams deliver fast."',
    ].join('\n');
    const csvFile = new File([csvContent], 'words.csv', { type: 'text/csv' });

    fireEvent.change(fileInput, { target: { files: [csvFile] } });

    // Phải hiện xem trước (2 dòng hợp lệ, 1 dòng lỗi) và KHÔNG tự gọi ghi trước khi xác nhận
    await screen.findByText(/Xem trước CSV: words\.csv/i);
    expect(screen.getByText(/Dòng 3/i)).toBeInTheDocument();
    expect(mockReplaceOfficialDeckWords).not.toHaveBeenCalled();

    // Bấm Hủy nhập CSV -> đóng xem trước, không ghi
    fireEvent.click(screen.getByRole('button', { name: /Hủy nhập CSV/i }));
    expect(screen.queryByText(/Xem trước CSV/i)).not.toBeInTheDocument();
    expect(mockReplaceOfficialDeckWords).not.toHaveBeenCalled();

    // Tải lại file CSV, thử lỗi quota trước -> bản xem trước & dữ liệu nháp vẫn được giữ lại
    fireEvent.change(fileInput, { target: { files: [csvFile] } });
    await screen.findByText(/Xem trước CSV: words\.csv/i);

    mockReplaceOfficialDeckWords.mockResolvedValueOnce({
      ok: false,
      error: {
        code: 'resource-exhausted',
        message: 'Hệ thống đang chạm giới hạn hạn mức (quota) hoặc tài nguyên Firestore.',
        retryable: true,
      },
    });

    const confirmBtn = screen.getByRole('button', { name: /Xác nhận nhập 2 từ hợp lệ và lưu/i });
    fireEvent.click(confirmBtn);

    await waitFor(() => {
      expect(screen.getByRole('alert').textContent).toContain('quota');
    });
    // Xem trước CSV vẫn còn nguyên để không mất công admin
    expect(screen.getByText(/Xem trước CSV: words\.csv/i)).toBeInTheDocument();

    // Chuyển sang chế độ "Thay toàn bộ từ của Tổ" và bấm double-click -> chỉ gọi service 1 lần với đúng 2 từ CSV
    const replaceRadio = screen.getByRole('radio', { name: /Thay toàn bộ từ của Tổ/i });
    fireEvent.click(replaceRadio);

    let resolveSave!: (val: ServiceResult<{ wordCount: number; words: unknown[] }>) => void;
    mockReplaceOfficialDeckWords.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveSave = resolve;
        }),
    );

    const confirmBtn2 = screen.getByRole('button', { name: /Xác nhận nhập 2 từ hợp lệ và lưu/i });
    fireEvent.click(confirmBtn2);
    fireEvent.click(confirmBtn2);

    expect(mockReplaceOfficialDeckWords).toHaveBeenCalledTimes(2); // 1 lần lỗi quota trước đó + 1 lần lần này (không double)
    const lastCallArgs = mockReplaceOfficialDeckWords.mock.calls[1];
    expect(lastCallArgs[1]).toBe('deck-basic');
    expect(lastCallArgs[2]).toHaveLength(2); // replace mode: chỉ 2 từ hợp lệ trong CSV

    await act(async () => {
      resolveSave({ ok: true, data: { wordCount: 2, words: lastCallArgs[2] } });
      await Promise.resolve();
    });

    await waitFor(() => {
      expect(screen.queryByText(/Xem trước CSV/i)).not.toBeInTheDocument();
      expect(screen.getByText(/Đã lưu danh sách 2 từ/i)).toBeInTheDocument();
    });
  });
});
