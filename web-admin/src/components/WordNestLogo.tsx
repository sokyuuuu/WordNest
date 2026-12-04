export function WordNestLogo({ size = 28 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 36 36"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
    >
      <rect width="36" height="36" rx="10" fill="#FFF8EC" stroke="#EADFCB" strokeWidth="1" />
      {/* Golden egg */}
      <ellipse cx="18" cy="14.5" rx="6.2" ry="7.8" fill="#FFC857" stroke="#8D6E4B" strokeWidth="1.6" />
      <ellipse cx="15.8" cy="12" rx="1.6" ry="2.4" fill="#FFF8EC" opacity="0.85" />
      {/* Woven bird nest */}
      <path
        d="M6.5 19.5C7.6 25.4 12.1 28.5 18 28.5C23.9 28.5 28.4 25.4 29.5 19.5C26 21.8 22.1 22.8 18 22.8C13.9 22.8 10 21.8 6.5 19.5Z"
        fill="#8D6E4B"
      />
      <path
        d="M8.5 22.5C11.6 24.4 14.8 25.2 18 25.2C21.2 25.2 24.4 24.4 27.5 22.5"
        stroke="#EADFCB"
        strokeWidth="1.4"
        strokeLinecap="round"
      />
      {/* Leaf accent */}
      <path
        d="M25.8 11.2C28.8 10.6 30.8 12.2 30.4 15C27.8 15.6 25.6 14 25.8 11.2Z"
        fill="#4CAF7A"
      />
    </svg>
  );
}
