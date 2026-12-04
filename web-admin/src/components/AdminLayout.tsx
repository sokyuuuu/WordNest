import { useState, type ReactNode } from 'react';
import { NavLink, useLocation } from 'react-router-dom';
import {
  BookOpen,
  LayoutDashboard,
  LogOut,
  Menu,
  Sparkles,
  Users,
  X,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { firebaseConfig, useEmulators } from '../lib/firebase';
import { WordNestLogo } from './WordNestLogo';

const NAV_ITEMS = [
  { to: '/', label: 'Tổng quan', icon: LayoutDashboard, end: true },
  { to: '/users', label: 'Người dùng', icon: Users, end: false },
  { to: '/official-decks', label: 'Kho Tổ chính thức', icon: BookOpen, end: false },
  { to: '/gemini-ai', label: 'Gemini AI', icon: Sparkles, end: false },
] as const;

export function AdminLayout({ children }: { children: ReactNode }) {
  const { session, logout } = useAuth();
  const [drawerOpen, setDrawerOpen] = useState(false);
  const location = useLocation();

  const envLabel = session?.isDemo
    ? 'Chế độ xem thử (DEV)'
    : useEmulators
      ? 'Firebase Emulator'
      : `Firebase · ${firebaseConfig.projectId}`;

  return (
    <div className="app-shell">
      {/* Mobile Header */}
      <header className="mobile-header">
        <div className="fl" style={{ gap: 8 }}>
          <WordNestLogo size={26} />
          <strong style={{ color: 'var(--wn-primary)', fontFamily: 'var(--wn-font-brand)' }}>
            WordNest Admin
          </strong>
        </div>
        <button
          type="button"
          className="btn btn-ghost"
          aria-label="Mở menu điều hướng"
          onClick={() => setDrawerOpen((v) => !v)}
        >
          {drawerOpen ? <X size={18} /> : <Menu size={18} />}
        </button>
      </header>

      <div
        className={`sidebar-backdrop ${drawerOpen ? 'open' : ''}`}
        onClick={() => setDrawerOpen(false)}
      />

      <aside className={`sidebar ${drawerOpen ? 'open' : ''}`} aria-label="Điều hướng chính">
        <div className="sidebar-top">
          <div className="logo-brand">
            <WordNestLogo size={28} />
            <span>WordNest Admin</span>
          </div>

          <nav style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            {NAV_ITEMS.map(({ to, label, icon: Icon, end }) => {
              const isUsersBranch = to === '/users' && location.pathname.startsWith('/users');
              return (
                <NavLink
                  key={to}
                  to={to}
                  end={end}
                  onClick={() => setDrawerOpen(false)}
                  className={({ isActive }) =>
                    `nav-link ${isActive || isUsersBranch ? 'active' : ''}`
                  }
                >
                  <Icon size={17} strokeWidth={2} />
                  <span>{label}</span>
                </NavLink>
              );
            })}
          </nav>
        </div>

        <div className="sidebar-footer">
          <div className="admin-profile-box">
            <div className="admin-email">{session?.email ?? 'Admin'}</div>
            <div className="admin-env">
              <span className={`env-dot ${session?.isDemo ? 'demo' : ''}`} />
              <span>{envLabel}</span>
            </div>
          </div>

          <button type="button" className="btn btn-ghost" onClick={() => void logout()}>
            <LogOut size={15} />
            <span>Đăng xuất</span>
          </button>
        </div>
      </aside>

      <main className="main-content">{children}</main>
    </div>
  );
}
