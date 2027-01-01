/** Which recordings make up a call, or null when something in it was never recorded. They are made by voice/teto.py. */
const FIXED = new Map(Object.entries({
  'No score': 'no-score', 'It is a draw': 'draw', 'Dart fell out': 'fell-out', 'Leg won': 'leg-won', 'Set won': 'set-won', Halved: 'halved', 'Shanghai!': 'shanghai',
  'Hole in one!': 'hole-in-one', Out: 'out', Armed: 'armed', 'Too many': 'too-many', 'Gotcha!': 'gotcha', Bust: 'bust',
}));
const number = (n: number): string[] | null => (n <= 100 || n === 180 ? [`${n}`] : n <= 180 ? ['100and', `${n - 100}`] : null);

export function clips(text: string): string[] | null {
  if (!text) return [];
  const two = /^(Dart fell out|Shanghai!)(?:\.)? (.+)$/.exec(text);
  if (two) { const a = clips(two[1]), b = clips(two[2].replace(/^\+/, '')); return a && b && [...a, ...b]; }
  const whole = FIXED.get(text);
  if (whole) return [whole];
  // names cannot be recorded ahead, so they are left out: the screen shows whose turn it is
  if (text.startsWith('Game shot, and the match')) return ['game-shot'];
  if (text.endsWith(' wins')) return ['game-over'];
  const m = /^(?:(.*), you require )?(\d{1,4})(?: (strokes|out!|missed))?$/s.exec(text), n = m && number(Number(m[2]));
  return n && [...(m![1] === undefined ? [] : ['you-require']), ...n, ...(m![3] ? [m![3].replace('!', '')] : [])];
}
