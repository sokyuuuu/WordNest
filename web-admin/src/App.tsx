import { BrowserRouter, Navigate, Outlet, Route, Routes, useLocation } from 'react-router-dom';
import { AuthProvider, useAuth } from './context/AuthContext';
import { AdminLayout } from './components/AdminLayout';
import { PageErrorBoundary } from './components/PageErrorBoundary';
import { LoginPage } from './pages/LoginPage';
import { OverviewPage } from './pages/OverviewPage';
import { UsersPage } from './pages/UsersPage';
import { UserDetailPage } from './pages/UserDetailPage';
import { OfficialDecksPage } from './pages/OfficialDecksPage';
import { GeminiAiPage } from './pages/GeminiAiPage';

export function RequireAdmin() {
  const { session, loading } = useAuth();
  const location = useLocation();

  if (loading) {
    return (
      <div className="login-page">
        <div className="card" style={{ padding: '24px 32px' }}>
          <div className="lbl">Đang kiểm tra phiên đăng nhập quản trị...</div>
        </div>
      </div>
    );
  }

  if (!session) {
    return <Navigate to="/login" replace />;
  }

  return (
    <AdminLayout>
      <PageErrorBoundary resetKey={location.pathname}>
        <Outlet />
      </PageErrorBoundary>
    </AdminLayout>
  );
}

export function AppRoutes() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route element={<RequireAdmin />}>
        <Route path="/" element={<OverviewPage />} />
        <Route path="/users" element={<UsersPage />} />
        <Route path="/users/:uid" element={<UserDetailPage />} />
        <Route path="/official-decks" element={<OfficialDecksPage />} />
        <Route path="/gemini-ai" element={<GeminiAiPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

export function App() {
  return (
    <AuthProvider>
      <BrowserRouter>
        <AppRoutes />
      </BrowserRouter>
    </AuthProvider>
  );
}
