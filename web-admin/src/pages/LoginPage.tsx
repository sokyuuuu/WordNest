import { useState, type FormEvent } from 'react';
import { Navigate } from 'react-router-dom';
import { Eye, EyeOff, ShieldAlert, Sparkles } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { WordNestLogo } from '../components/WordNestLogo';

export function LoginPage() {
  const { session, loading, authError, isConfigured, canUseDemo, login, enterDemoMode, clearError } =
    useAuth();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [localError, setLocalError] = useState<string | null>(null);

  if (!loading && session) {
    return <Navigate to="/" replace />;
  }

  const displayedError = localError ?? authError;
  const isNonAdminWarning = Boolean(displayedError?.includes('không có quyền admin'));

  async function handleSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    clearError();
    setLocalError(null);

    const trimmedEmail = email.trim();
    if (!trimmedEmail || !password) {
      setLocalError('Vui lòng nhập đầy đủ email và mật khẩu quản trị.');
      return;
    }

    setSubmitting(true);
    try {
      await login(trimmedEmail, password);
    } catch {
      // Lỗi đã được lưu trong AuthContext.authError
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="login-page">
      <div className="card login-card">
        <div className="logo-brand" style={{ padding: 0 }}>
          <WordNestLogo size={30} />
          <span>WordNest Admin</span>
        </div>

        <div>
          <h1 className="page-title" style={{ fontSize: 22 }}>
            Đăng nhập quản trị
          </h1>
          <div className="lbl" style={{ marginTop: 4 }}>
            Chỉ tài khoản có quyền admin mới truy cập được.
          </div>
        </div>

        <form onSubmit={handleSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 14 }} noValidate>
          <div className="field">
            <label htmlFor="em" className="lbl">
              Email
            </label>
            <input
              id="em"
              type="email"
              autoComplete="username"
              className="inp inp-lg"
              placeholder="admin@example.com"
              value={email}
              onChange={(e) => {
                setEmail(e.target.value);
                if (localError) setLocalError(null);
              }}
              disabled={submitting}
            />
          </div>

          <div className="field">
            <label htmlFor="pw" className="lbl">
              Mật khẩu
            </label>
            <div className="password-wrap">
              <input
                id="pw"
                type={showPassword ? 'text' : 'password'}
                autoComplete="current-password"
                className="inp inp-lg"
                placeholder="Nhập mật khẩu"
                value={password}
                onChange={(e) => {
                  setPassword(e.target.value);
                  if (localError) setLocalError(null);
                }}
                disabled={submitting}
              />
              <button
                type="button"
                className="icon-btn password-toggle"
                onClick={() => setShowPassword((v) => !v)}
                aria-label={showPassword ? 'Ẩn mật khẩu' : 'Hiện mật khẩu'}
              >
                {showPassword ? <EyeOff size={17} /> : <Eye size={17} />}
              </button>
            </div>
          </div>

          <button
            type="submit"
            className="btn btn-lg"
            style={{ width: '100%', marginTop: 2 }}
            disabled={submitting || !isConfigured}
          >
            {submitting ? 'Đang kiểm tra quyền admin...' : 'Đăng nhập'}
          </button>
        </form>

        {displayedError && (
          <div
            className={`banner ${isNonAdminWarning ? 'warn' : 'error'}`}
            role="alert"
            style={{ fontWeight: 500 }}
          >
            <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap' }}>
              <ShieldAlert size={17} style={{ flex: 'none', marginTop: 2 }} />
              <span>{displayedError}</span>
            </div>
          </div>
        )}

        {!isConfigured && (
          <div className="banner info" style={{ flexDirection: 'column', gap: 8 }}>
            <div>
              <strong>Chưa cấu hình Firebase Web SDK.</strong> Tạo file{' '}
              <code className="mono">web-admin/.env.local</code> từ{' '}
              <code className="mono">.env.example</code> và điền{' '}
              <code className="mono">VITE_FIREBASE_API_KEY</code>,{' '}
              <code className="mono">VITE_FIREBASE_APP_ID</code> của project{' '}
              <code className="mono">wordnest-10964</code>.
            </div>
          </div>
        )}

        {canUseDemo && (
          <div
            style={{
              borderTop: '1px solid var(--wn-border-row)',
              paddingTop: 14,
              display: 'flex',
              flexDirection: 'column',
              gap: 8,
            }}
          >
            <button
              type="button"
              className="btn btn-secondary"
              style={{ width: '100%' }}
              onClick={enterDemoMode}
            >
              <Sparkles size={16} />
              Vào chế độ xem thử (dữ liệu mẫu DEV)
            </button>
            <div className="lbl" style={{ fontSize: 12, textAlign: 'center' }}>
              Chỉ hiển thị khi chạy local dev; bản production luôn yêu cầu custom claim{' '}
              <code className="mono">admin: true</code>.
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
