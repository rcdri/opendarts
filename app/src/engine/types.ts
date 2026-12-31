import type { Dart } from './board';

export type OptValue = string | number | boolean;
export type Opts = Record<string, OptValue>;

export interface OptSpec {
  key: string;
  label: string;
  def: OptValue;
  /** Omit for a yes/no switch. */
  choices?: { v: OptValue; label: string }[];
}

/** A thing worth aiming at right now. The board lights these up and bots throw at the first one. */
export interface Aim {
  s: number;
  m: number;
}

export interface Cell {
  label: string;
  value: string;
  tone?: 'good' | 'bad' | 'dim' | 'now';
}

/** What a scoreboard shows for one player. */
export interface Col {
  main: string;
  sub?: string;
  out?: boolean;
  cells?: Cell[];
}

export interface Game<P = any> {
  opts: Opts;
  n: number;
  p: P[];
  cur: number;
  /** Rounds start at 1 and go up when play returns to the first player. */
  round: number;
  first: number;
  turn: Dart[];
  turnDone: boolean;
  /** Short message about the turn, for example "Bust". */
  note: string;
  over: boolean;
  winner: number | null;
  /** Players who take no more turns. */
  outs: boolean[];
  shared: any;
}

export type Verdict = void | 'end' | 'win' | 'over';

export interface Rules<P = any> {
  id: string;
  name: string;
  group: 'match' | 'practice' | 'party';
  blurb: string;
  how: string;
  min: number;
  max: number;
  opts: OptSpec[];
  perTurn?: number | ((g: Game<P>) => number);
  setup(g: Game<P>, rnd: () => number): P[];
  startTurn?(g: Game<P>): void;
  /** Called for each dart after it was added to g.turn. */
  dart(g: Game<P>, d: Dart): Verdict;
  /** Called once when the turn is complete, however it ended. */
  turnEnd?(g: Game<P>): Verdict;
  aim(g: Game<P>): Aim[];
  headline(g: Game<P>): string;
  col(g: Game<P>, i: number): Col;
  /** Final ordering value, highest first. */
  rank?(g: Game<P>, i: number): number;
}

export type Ev = { t: 'd'; d: Dart } | { t: 'n' };

export interface Player {
  id: string;
  name: string;
  color: string;
  /** Bots carry a level from 1 to 10. */
  bot?: number;
}

export interface Match {
  id: string;
  game: string;
  opts: Opts;
  players: Player[];
  seed: number;
  at: number;
  ev: Ev[];
}
