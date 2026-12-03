import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { StatusPill } from './StatusPill';

describe('StatusPill defensive rendering (T021 / FR-003)', () => {
  it('renders known statuses and handles uppercase/whitespace variants such as BIRD', () => {
    const { rerender } = render(<StatusPill status="egg" count="3" />);
    expect(screen.getByText('Trứng · 3')).toBeInTheDocument();

    rerender(<StatusPill status="  CHICK  " />);
    expect(screen.getByText('Chim non')).toBeInTheDocument();

    rerender(<StatusPill status="BIRD" />);
    expect(screen.getByText('Chim bay')).toBeInTheDocument();
  });

  it('falls back to "Không xác định" without crashing for unknown, empty, null, or undefined values', () => {
    const { rerender } = render(<StatusPill status="mastered" />);
    expect(screen.getByText('Không xác định')).toBeInTheDocument();

    rerender(<StatusPill status="" />);
    expect(screen.getByText('Không xác định')).toBeInTheDocument();

    rerender(<StatusPill status={null} />);
    expect(screen.getByText('Không xác định')).toBeInTheDocument();

    rerender(<StatusPill status={undefined} />);
    expect(screen.getByText('Không xác định')).toBeInTheDocument();
  });
});
