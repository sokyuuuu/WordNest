import { Component, type ErrorInfo, type ReactNode } from 'react';
import { AlertTriangle, RefreshCw } from 'lucide-react';

interface PageErrorBoundaryProps {
  resetKey: string;
  children: ReactNode;
}

interface PageErrorBoundaryState {
  hasError: boolean;
  errorMessage: string | null;
}

/**
 * Vùng phục hồi lỗi hiển thị cấp trang (FR-002):
 * Đặt bên trong `AdminLayout` quanh `<Outlet />` để thanh điều hướng và nút Đăng xuất luôn dùng được.
 * Tự động reset khi đổi route (`resetKey`) hoặc khi bấm nút Thử lại.
 */
export class PageErrorBoundary extends Component<PageErrorBoundaryProps, PageErrorBoundaryState> {
  state: PageErrorBoundaryState = {
    hasError: false,
    errorMessage: null,
  };

  static getDerivedStateFromError(error: Error): PageErrorBoundaryState {
    return {
      hasError: true,
      errorMessage: error?.message || 'Đã xảy ra lỗi hiển thị không mong muốn.',
    };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    console.error('[PageErrorBoundary] Lỗi hiển thị trang:', error, info.componentStack);
  }

  componentDidUpdate(prevProps: PageErrorBoundaryProps): void {
    if (this.state.hasError && prevProps.resetKey !== this.props.resetKey) {
      this.setState({ hasError: false, errorMessage: null });
    }
  }

  handleRetry = () => {
    this.setState({ hasError: false, errorMessage: null });
  };

  render() {
    if (this.state.hasError) {
      return (
        <div className="card" role="alert" style={{ maxWidth: 680 }}>
          <div className="fl" style={{ alignItems: 'flex-start', flexWrap: 'nowrap', marginBottom: 12 }}>
            <AlertTriangle size={22} color="var(--wn-danger)" style={{ flex: 'none', marginTop: 2 }} />
            <div>
              <strong style={{ fontSize: 16 }}>Trang này vừa gặp sự cố hiển thị</strong>
              <div className="lbl" style={{ marginTop: 4 }}>
                Bạn có thể bấm Thử lại hoặc chuyển sang mục khác trên thanh điều hướng bên trái.
              </div>
              {this.state.errorMessage && (
                <div className="lbl mono" style={{ marginTop: 8, color: 'var(--wn-danger-text)' }}>
                  Chi tiết: {this.state.errorMessage}
                </div>
              )}
            </div>
          </div>
          <button type="button" className="btn" onClick={this.handleRetry}>
            <RefreshCw size={15} />
            Thử lại
          </button>
        </div>
      );
    }

    return this.props.children;
  }
}
