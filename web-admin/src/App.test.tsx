import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RequireAdmin } from './App';

const logoutMock = vi.fn(async () => {});

vi.mock('./context/AuthContext', () => ({
  useAuth: () => ({
    session: {
      uid: 'admin-1',
      email: 'admin@wordnest.app',
      displayName: 'Admin',
      isDemo: false,
    },
    loading: false,
    authReady: true,
    isDemoMode: false,
    authError: null,
    isConfigured: true,
    canUseDemo: true,
    login: vi.fn(),
    enterDemoMode: vi.fn(),
    logout: logoutMock,
    clearError: vi.fn(),
  }),
}));

vi.mock('./lib/firebase', () => ({
  firebaseConfig: { projectId: 'demo-wordnest' },
  useEmulators: true,
}));

describe('App PageErrorBoundary recovery (T020 / SC-002)', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    logoutMock.mockClear();
  });

  it('catches page render crash while keeping sidebar navigation and logout working, and recovers on retry or route change', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    let shouldCrash = true;

    function FlakyPage() {
      if (shouldCrash) {
        throw new Error('Crash dữ liệu bảng');
      }
      return <div>Trang phục hồi thành công</div>;
    }

    function HealthyPage() {
      return <div>Trang người dùng bình thường</div>;
    }

    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={['/official-decks']}>
        <Routes>
          <Route element={<RequireAdmin />}>
            <Route path="/official-decks" element={<FlakyPage />} />
            <Route path="/users" element={<HealthyPage />} />
          </Route>
        </Routes>
      </MemoryRouter>,
    );

    // Hiển thị fallback lỗi thay vì trang trắng
    expect(screen.getByRole('alert')).toHaveTextContent('Trang này vừa gặp sự cố hiển thị');
    expect(screen.getByRole('alert')).toHaveTextContent('Crash dữ liệu bảng');

    // Thanh điều hướng và nút Đăng xuất vẫn hoạt động
    const logoutBtn = screen.getByRole('button', { name: /Đăng xuất/i });
    await user.click(logoutBtn);
    expect(logoutMock).toHaveBeenCalledTimes(1);

    // Chuyển sang route khác tự reset boundary
    await user.click(screen.getByRole('link', { name: /Người dùng/i }));
    expect(screen.getByText('Trang người dùng bình thường')).toBeInTheDocument();

    // Quay lại trang lỗi rồi bấm Thử lại sau khi hết lỗi -> phục hồi
    await user.click(screen.getByRole('link', { name: /Kho Tổ chính thức/i }));
    expect(screen.getByRole('alert')).toBeInTheDocument();

    shouldCrash = false;
    await user.click(screen.getByRole('button', { name: /Thử lại/i }));
    expect(screen.getByText('Trang phục hồi thành công')).toBeInTheDocument();
  });
});
