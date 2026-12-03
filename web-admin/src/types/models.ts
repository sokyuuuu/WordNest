export type WordStatusKey = 'egg' | 'chick' | 'bird';

export type OfficialDeckCategory = 'Cơ bản' | 'IELTS' | 'TOEIC' | 'Chủ đề';

export type OfficialDeckIcon =
  | 'book'
  | 'plane'
  | 'globe'
  | 'bulb'
  | 'briefcase'
  | 'school'
  | 'code'
  | 'music'
  | 'favorite'
  | 'star';

export type OfficialDeckColor = 'mint' | 'yellow' | 'grey' | 'pink' | 'teal';

export interface OfficialDeckRevision {
  seconds: number;
  nanoseconds: number;
}

export interface UserProfile {
  uid: string;
  email: string | null;
  displayName: string | null;
  photoUrl: string | null;
  isActive: boolean;
  createdAt: string | null;
  updatedAt: string | null;
  lastLoginAt: string | null;
}

export interface DeckRecord {
  deckId: string;
  userId: string;
  nameDeck: string;
  description: string | null;
  createAt: string | null;
  updatedAt: string | null;
  icon: string;
  color: string;
  deleted: boolean;
  isLegacySchema: boolean;
}

export interface WordRecord {
  wordId: string;
  userId: string;
  deckId: string;
  term: string;
  meaning: string;
  phonetic: string | null;
  example: string | null;
  note: string | null;
  status: WordStatusKey;
  correctStreak: number;
  wrongCount: number;
  intervalDays: number;
  nextReviewAt: string | null;
  lastReviewedAt: string | null;
  createAt: string | null;
  updatedAt: string | null;
  deleted: boolean;
}

export interface UserSummary {
  uid: string;
  email: string | null;
  displayName: string | null;
  hasProfile: boolean;
  deckCount: number;
  wordCount: number;
  dueTodayCount: number;
  eggCount: number;
  chickCount: number;
  birdCount: number;
  lastSyncedAt: string | null;
}

export interface OverviewStats {
  totalUsers: number;
  totalDecks: number;
  totalWords: number;
  statusCounts: Record<WordStatusKey, number>;
  skippedJunkDecks: number;
  skippedJunkWords: number;
}

export interface AdminDataset {
  stats: OverviewStats;
  users: UserSummary[];
  decksByUser: Record<string, DeckRecord[]>;
  wordsByUser: Record<string, WordRecord[]>;
  fetchedAt: string;
  source: 'firestore' | 'demo';
}

export interface UserDetailData {
  summary: UserSummary;
  decks: DeckRecord[];
  words: WordRecord[];
  skippedJunkDecks: number;
  skippedJunkWords: number;
  fetchedAt: string;
  source: 'firestore' | 'demo';
}

export interface OfficialDeckWord {
  term: string;
  meaning: string;
  phonetic: string | null;
  example: string | null;
  note?: string | null;
  status?: WordStatusKey;
}

export interface OfficialDeckWordWrite {
  term: string;
  meaning: string;
  phonetic: string | null;
  example: string | null;
  note: string | null;
  status: WordStatusKey;
}

export interface OfficialDeck {
  deckId: string;
  name: string;
  description: string;
  category: OfficialDeckCategory;
  wordCount: number;
  version: string;
  visible: boolean;
  order?: number;
  icon: string;
  color: string;
  createdAt?: string | null;
  updatedAt: string;
  createdBy?: string | null;
  updatedBy?: string | null;
  updatedAtRevision?: OfficialDeckRevision | null;
  isLegacySchema?: boolean;
  diagnosticReasons?: string[];
  canRepair?: boolean;
  source: 'firestore' | 'app-seed';
  words: OfficialDeckWord[];
}

export interface OfficialDeckDiagnostic {
  deckId: string;
  name: string | null;
  reasons: string[];
  canRepair: boolean;
}

export interface OfficialDeckMetadataInput {
  name: string;
  description: string;
  category: OfficialDeckCategory;
  icon: OfficialDeckIcon;
  color: OfficialDeckColor;
  version: string;
  order: number;
  visible?: boolean;
}

export interface OfficialDeckCreateInput extends OfficialDeckMetadataInput {
  words?: OfficialDeckWord[];
}

export type OfficialDeckServiceErrorCode =
  | 'permission-denied'
  | 'unauthenticated'
  | 'failed-precondition'
  | 'unavailable'
  | 'deadline-exceeded'
  | 'invalid-input'
  | 'duplicate-term'
  | 'document-too-large'
  | 'conflict'
  | 'not-found'
  | 'resource-exhausted'
  | 'demo-blocked'
  | 'unknown';

export interface OfficialDeckServiceError {
  code: OfficialDeckServiceErrorCode;
  message: string;
  retryable: boolean;
  fieldErrors?: Record<string, string>;
}

export type ServiceResult<T> =
  | { ok: true; data: T }
  | { ok: false; error: OfficialDeckServiceError };

export interface AdminContext {
  db: import('firebase/firestore').Firestore;
  uid: string;
  email: string;
  isDemo: false;
}

export interface SeedOfficialDecksSummary {
  created: number;
  skipped: number;
  createdIds: string[];
  skippedIds: string[];
}

export interface OfficialDecksListData {
  decks: OfficialDeck[];
  diagnostics: OfficialDeckDiagnostic[];
  source: 'firestore' | 'app-seed-preview';
}

export interface AiProxyConfig {
  model: string;
  dailyLimitPerUser: number;
  enabled: boolean;
  status: 'active' | 'not-deployed' | 'disabled';
  updatedAt: string | null;
}

export interface AiProxyLog {
  id: string;
  timestamp: string;
  uid: string;
  task: string;
  tokens: number;
  outcome: 'success' | 'rate_limited' | 'error';
}

export interface AiProxyDashboardData {
  requestsToday: number;
  errorRatePercent: number;
  tokensToday: number;
  activeAiUsers: number;
  config: AiProxyConfig;
  recentLogs: AiProxyLog[];
  source: 'firestore' | 'demo' | 'empty-live';
}
